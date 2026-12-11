/*
 * The contents of this file are subject to the terms of the Common Development and
 * Distribution License (the License). You may not use this file except in compliance with the
 * License.
 *
 * You can obtain a copy of the License at legal/CDDLv1.0.txt. See the License for the
 * specific language governing permission and limitations under the License.
 *
 * When distributing Covered Software, include this CDDL Header Notice in each file and include
 * the License file at legal/CDDLv1.0.txt. If applicable, add the following below the CDDL
 * Header, with the fields enclosed by brackets [] replaced by your own identifying
 * information: "Portions copyright [year] [name of copyright owner]".
 *
 * Copyright 2026 3A Systems, LLC.
 */

/*global require, exports, java */

/**
 * Tests the router-authz.js helpers and the default workflow definition access policy.
 *
 * router-authz.js is a script, not a module: it declares its helper functions at top level and
 * then evaluates the current request against the access configuration. The fixture evaluates
 * both scripts in a shared scope with stubbed host globals and captures the access decision.
 */
exports.test = function () {
    var source = readClasspathResource("bin/defaults/script/router-authz.js"),
        accessSource = readClasspathResource("script/access.js"),
        helpers = evaluateRouter({ method: "read", resourcePath: "info/ping" });

    [
        // function, list, value, expected, description
        ["contains", ["a", "b"], "b", true, "present element is found"],
        ["contains", ["a", "b"], "c", false, "absent element is not found"],
        ["contains", ["a", "b"], undefined, false, "undefined must not match the slot past the end of the list"],
        ["contains", [], undefined, false, "undefined is not contained in an empty list"],
        ["containsIgnoreCase", ["Admin"], "admin", true, "match is case-insensitive"],
        ["containsIgnoreCase", ["admin"], "user", false, "absent element is not found"],
        ["containsIgnoreCase", [], undefined, false, "undefined is not contained in an empty list"],
        ["containsIgnoreCase", ["a"], undefined, false, "undefined must not match the slot past the end of the list"]
    ].forEach(function (testcase) {
        var fn = testcase[0], list = testcase[1], value = testcase[2], expected = testcase[3], scenario = testcase[4],
            actual = helpers[fn](list, value);
        if (actual !== expected) {
            throw { "message": fn + ": " + scenario + " - got <" + actual + ">, expected <" + expected + ">" };
        }
    });

    // the openidm-cert rule of access.js: POST managed/user?_action=patch&_queryId=for-userName&uid=...
    // is an action request, so its _queryId is an additional parameter, not request.queryId
    [
        // additionalParameters, expected, description
        [{ _queryId: "for-userName", uid: "DDOE" }, true, "patch-by-query with the allowed _queryId"],
        [{ _queryFilter: "true" }, false, "patch-by-query without _queryId"],
        [{ _queryId: "query-all-ids" }, false, "patch-by-query with another _queryId"]
    ].forEach(function (testcase) {
        var additionalParameters = testcase[0], expected = testcase[1], scenario = testcase[2],
            actual = evaluateRouter({ method: "action", action: "patch", resourcePath: "managed/user",
                    additionalParameters: additionalParameters, content: [] })
                .isQueryOneOf({ "managed/user": ["for-userName"] });
        if (actual !== expected) {
            throw { "message": "isQueryOneOf: " + scenario + " - got <" + actual + ">, expected <" + expected + ">" };
        }
    });

    var managedConfig = {
        objects: [{
            name: "example",
            schema: {
                properties: {
                    title: { userEditable: true },
                    status: { userEditable: false }
                }
            }
        }]
    };
    [
        // changed fields, expected, description
        [["title", "extra"], true, "allows editable and excepted fields"],
        [["status", "extra"], false, "denies a non-editable field before an exception"],
        [["extra", "status"], false, "denies a non-editable field after an exception"]
    ].forEach(function (testcase) {
        var patchOperations = testcase[0].map(function (propertyName) {
                return { field: "/" + propertyName };
            }),
            actual = evaluateRouter({ method: "patch", resourcePath: "managed/example/record",
                patchOperations: patchOperations }, null, { read: function () { return managedConfig; } })
                .onlyEditableManagedObjectProperties("example", ["extra"]);
        if (actual !== testcase[1]) {
            throw { "message": "onlyEditableManagedObjectProperties: " + testcase[2]
                + " - got <" + actual + ">, expected <" + testcase[1] + ">" };
        }
    });

    testWorkflowDefinitionAccess();

    function testWorkflowDefinitionAccess() {
        var authorization = { id: "test-user", component: "managed/user", roles: ["openidm-authorized"] },
            openidm = {
                read: function (path) {
                    if (path !== "endpoint/getprocessesforuser") {
                        throw { "message": "Unexpected read: " + path };
                    }
                    return { processes: [{ _id: "visible-process" }] };
                }
            };

        assertAccess("read", "visible-process", true);
        assertAccess("read", "unlisted-process", false);
        ["create", "update", "delete", "patch", "query", "script"].forEach(function (method) {
            assertAccess(method, "visible-process", false);
        });
        // The action name satisfies the rule's action filter so this checks the method restriction.
        assertAccess("action", "visible-process", false, "read");

        function assertAccess(method, definitionId, expected, action) {
            var request = { method: method, resourcePath: "workflow/processdefinition/" + definitionId, action: action },
                actual = evaluateRouter(request, authorization, openidm).allowed;
            if (actual !== expected) {
                throw { "message": method + " " + request.resourcePath
                    + ": allowed=" + actual + ", expected=" + expected };
            }
        }
    }

    function evaluateRouter(request, authorization, openidm) {
        var context = { security: { authorization: authorization || { roles: [] } } },
            logger = { debug: function () {}, trace: function () {} },
            identityServer = { getProjectLocation: function () { return ""; } },
            httpAccessConfig = { configs: [] },
            load = function () {},
            allowed = true;

        // OpenIDM loads access.js into the router's scope. Evaluate it here before running the router.
        eval(accessSource);
        try {
            eval(source);
        } catch (e) {
            if (!e || e.code !== 403) {
                throw e;
            }
            allowed = false;
        }
        return {
            allowed: allowed,
            contains: contains,
            containsIgnoreCase: containsIgnoreCase,
            isQueryOneOf: isQueryOneOf,
            onlyEditableManagedObjectProperties: onlyEditableManagedObjectProperties
        };
    }

    function readClasspathResource(path) {
        var url = java.lang.Thread.currentThread().getContextClassLoader().getResource(path),
            scanner,
            text;
        if (url === null) {
            throw { "message": "classpath resource not found: " + path };
        }
        scanner = new java.util.Scanner(url.openStream(), "UTF-8").useDelimiter("\\A");
        text = scanner.hasNext() ? scanner.next() : "";
        scanner.close();
        return String(text);
    }
};
