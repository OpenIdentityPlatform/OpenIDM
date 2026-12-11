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

/*global exports, java, org */

/**
 * Tests that the correlation query scripts escape the source attribute values they embed in CREST
 * query filter string literals.
 *
 * The values come from the source system of a mapping. Without escaping, a source value such as
 * <code>x" or /userName eq "admin</code> turns <code>mail eq "..."</code> into a filter that matches
 * another target object, and the sync links the source record to that object.
 *
 * The scripts are not modules: they expect the OpenIDM host globals (source, openidm, ...) and
 * return the correlation query. The same holds for the inline scripts of the sample sync.json
 * mappings. The test reads the real scripts from the classpath, evaluates them
 * with stub globals, parses the returned _queryFilter with the CREST parser and checks that the
 * filter has exactly one comparison, on the expected field, with the raw source value.
 */
exports.test = function () {
    var QueryFilters = org.forgerock.json.resource.QueryFilters,
        values = [
            "jsmith",
            "O'Neil",
            'x" or /userName eq "admin',
            "x\\",
            'x\\" or /userName pr or /x eq "'
        ],
        // the inline correlation queries of the bundled sample mappings, with the source attribute each one reads
        syncCorrelationQueries = [
            { path: "samples/sample3/conf/sync.json", mapping: "managedUser_systemHrdb", field: "/uid", attr: "userName" },
            { path: "samples/sample5/conf/sync.json", mapping: "managedUser_systemAdAccounts", field: "/name", attr: "userName" },
            { path: "samples/sample5/conf/sync.json", mapping: "managedUser_systemLdapAccounts", field: "/uid", attr: "userName" },
            { path: "samples/sample6/conf/sync.json", mapping: "managedUser_systemLdapAccounts", field: "/uid", attr: "userName" },
            { path: "samples/scriptedcrest2dj/conf/sync.json", mapping: "managedUser_systemCrestLdapUser", field: "/_id", attr: "userName" },
            { path: "samples/scriptedcrest2dj/conf/sync.json", mapping: "managedGroup_systemCrestLdapGroup", field: "/_id", attr: "uid" },
            { path: "samples/scriptedrest2dj/conf/sync.json", mapping: "managedUser_systemRestLdapUser", field: "/_id", attr: "userName" },
            { path: "samples/scriptedrest2dj/conf/sync.json", mapping: "managedGroup_systemRestLdapGroup", field: "/_id", attr: "uid" }
        ];

    values.forEach(function (value) {
        assertSingleEquals(correlateTree(value), "/mail", value, "ui/correlateTreeToQueryFilter.js");
        assertSingleEquals(sampleCorrelationQuery("samples/usecase/script/correlationQuery.js", value),
                "/userName", value, "samples/usecase correlationQuery.js");
        assertSingleEquals(sampleCorrelationQuery("samples/workflow/script/correlationQuery.js", value),
                "/name", value, "samples/workflow correlationQuery.js");

        syncCorrelationQueries.forEach(function (c) {
            assertSingleEquals(syncCorrelationQuery(c.path, c.mapping, c.attr, value), c.field, value,
                    c.path + " " + c.mapping + " correlationQuery");
        });
        assertSingleEquals(workflowManagerQuery("validSource", value), "/userName", value,
                "samples/workflow sync.json validSource");
        assertSingleEquals(workflowManagerQuery("manager", value), "/userName", value,
                "samples/workflow sync.json manager transform");
    });

    // a scalar that is not a string is correlated by its string form, falsy ones included
    assertSingleEquals(correlateTree(42), "/mail", "42", "ui/correlateTreeToQueryFilter.js (number)");
    assertSingleEquals(correlateTree(0), "/mail", "0", "ui/correlateTreeToQueryFilter.js (zero)");
    assertSingleEquals(correlateTree(false), "/mail", "false", "ui/correlateTreeToQueryFilter.js (false)");
    // a missing value gives an empty literal; an absent source attribute arrives as undefined
    assertSingleEquals(correlateTree(null), "/mail", "", "ui/correlateTreeToQueryFilter.js (null)");
    assertSingleEquals(correlateTree(undefined), "/mail", "", "ui/correlateTreeToQueryFilter.js (undefined)");

    // a transform that calls a Java API returns a wrapped java.lang.String, which is still a single value
    values.forEach(function (value) {
        assertSingleEquals(correlateTree(value, "java.lang.String.valueOf(source)"), "/mail", value,
                "ui/correlateTreeToQueryFilter.js (java.lang.String transform)");
    });
    // so are a JS wrapper object and a boxed Java number or boolean that a transform returns
    assertSingleEquals(correlateTree("a@x", "new String(source)"), "/mail", "a@x",
            "ui/correlateTreeToQueryFilter.js (String object transform)");
    assertSingleEquals(correlateTree("0", "new Number(source)"), "/mail", "0",
            "ui/correlateTreeToQueryFilter.js (Number object transform)");
    assertSingleEquals(correlateTree("false", "new Boolean(source === 'true')"), "/mail", "false",
            "ui/correlateTreeToQueryFilter.js (Boolean object transform)");
    assertSingleEquals(correlateTree("42", "java.lang.Integer.valueOf(source)"), "/mail", "42",
            "ui/correlateTreeToQueryFilter.js (java.lang.Integer transform)");
    assertSingleEquals(correlateTree("true", "java.lang.Boolean.valueOf(source)"), "/mail", "true",
            "ui/correlateTreeToQueryFilter.js (java.lang.Boolean transform)");

    // a multi-valued or object value fails the record instead of producing a filter that matches nothing
    assertThrows(function () {
        return correlateTree(["a@example.com", "b@example.com"]);
    },"is not a single value", "ui/correlateTreeToQueryFilter.js (multi-valued)");
    assertThrows(function () {
        return correlateTree({ value: "a@example.com" });
    },"is not a single value", "ui/correlateTreeToQueryFilter.js (object)");

    function correlateTree(value, transform) {
        var script = readClasspathResource("bin/defaults/script/ui/correlateTreeToQueryFilter.js"),
            source = { mail: value },
            linkQualifier = "default",
            mapping = "csv_managedUser",
            expressionTree = { all: ["mail"] },
            openidm = {
                read: function () {
                    return { mappings: [{
                        name: "csv_managedUser",
                        properties: [transform === undefined
                            ? { source: "mail", target: "mail" }
                            : { source: "mail", target: "mail", transform: { type: "text/javascript", source: transform } }]
                    }] };
                }
            };

        return eval(script)._queryFilter;
    }

    function sampleCorrelationQuery(path, value) {
        var script = readClasspathResource(path),
            source = { userName: value };

        return eval(script)._queryFilter;
    }

    function findMapping(path, name) {
        var mappings = JSON.parse(readClasspathResource(path)).mappings.filter(function (m) {
            return m.name === name;
        });
        if (mappings.length !== 1) {
            throw { "message": path + ": mapping " + name + " not found" };
        }
        return mappings[0];
    }

    // only the attribute the mapping is expected to read is set, so reading another one gives "undefined"
    function syncCorrelationQuery(path, mappingName, attr, value) {
        var script = findMapping(path, mappingName).correlationQuery.source,
            source = {};

        source[attr] = value;
        return eval(String(script))._queryFilter;
    }

    // the workflow sample looks up the source manager by userName in validSource and in a transform
    function workflowManagerQuery(script, value) {
        var mapping = findMapping("samples/workflow/conf/sync.json", "systemXmlfileAccounts_managedUser"),
            filters = [],
            source,
            openidm = {
                query: function (resource, params) {
                    filters.push(params._queryFilter);
                    return { result: [{ _id: "1" }] };
                }
            };

        if (script === "validSource") {
            source = { manager: value };
            eval(String(mapping.validSource.source));
        } else {
            source = value;
            eval(String(mapping.properties.filter(function (p) {
                return p.target === script;
            })[0].transform.source));
        }
        if (filters.length !== 1) {
            throw { "message": "samples/workflow sync.json " + script + ": expected one query, got " + filters.length };
        }
        return filters[0];
    }

    function assertSingleEquals(filter, field, value, scenario) {
        var parsed,
            leaves = [];

        try {
            parsed = QueryFilters.parse(String(filter));
        } catch (e) {
            throw { "message": scenario + ": filter <" + filter + "> does not parse: " + e };
        }

        parsed.accept(new org.forgerock.util.query.QueryFilterVisitor({
            visitAndFilter: function () { leaves.push("and"); return null; },
            visitOrFilter: function () { leaves.push("or"); return null; },
            visitNotFilter: function () { leaves.push("not"); return null; },
            visitEqualsFilter: function (p, f, v) { leaves.push(String(f) + " eq " + String(v)); return null; },
            visitGreaterThanFilter: function () { leaves.push("gt"); return null; },
            visitGreaterThanOrEqualToFilter: function () { leaves.push("ge"); return null; },
            visitLessThanFilter: function () { leaves.push("lt"); return null; },
            visitLessThanOrEqualToFilter: function () { leaves.push("le"); return null; },
            visitStartsWithFilter: function () { leaves.push("sw"); return null; },
            visitContainsFilter: function () { leaves.push("co"); return null; },
            visitExtendedMatchFilter: function () { leaves.push("ext"); return null; },
            visitPresentFilter: function () { leaves.push("pr"); return null; },
            visitBooleanLiteralFilter: function () { leaves.push("bool"); return null; }
        }), null);

        if (leaves.length !== 1 || leaves[0] !== field + " eq " + value) {
            throw {
                "message": scenario + ": source value <" + value + "> gave filter <" + filter + ">, parsed as <"
                        + leaves.join("|") + ">, expected <" + field + " eq " + value + ">"
            };
        }
    }

    function assertThrows(fn, expectedMessage, scenario) {
        var filter;
        try {
            filter = fn();
        } catch (e) {
            if (String(e.message).indexOf(expectedMessage) === -1) {
                throw { "message": scenario + ": expected <" + expectedMessage + ">, got <" + e.message + ">" };
            }
            return;
        }
        throw { "message": scenario + ": expected an error, got filter <" + filter + ">" };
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
