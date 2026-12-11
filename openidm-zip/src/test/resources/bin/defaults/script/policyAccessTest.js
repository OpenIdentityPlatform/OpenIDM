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

/*global exports, java */

exports.test = function () {
    var loader = java.lang.Thread.currentThread().getContextClassLoader(),
        scanner = new java.util.Scanner(loader.getResourceAsStream("bin/defaults/script/policy.js"), "UTF-8")
            .useDelimiter("\\A"),
        source = String(scanner.next());
    scanner.close();

    checkPolicy("validateProperty", function () { return null; }, { password: "Morgan_42" }, true,
        "Validation should work with no readable profile");
    checkPolicy("validateObject", function () { return { givenName: "Morgan" }; }, { password: "Morgan_42" }, false,
        "Validation should use readable profile attributes");
    checkPolicy("validateObject", function () { return null; },
        { givenName: "Morgan", password: "Morgan_42" }, false,
        "Validation should work with supplied profile attributes");
    checkPolicy("validateObject", undefined, { password: "Morgan_42" }, false,
        "Internal validation should still use stored profile attributes");

    checkPolicy("validateProperty", function () { return null; },
        { givenName: "A.B", password: "A0B_4284" }, true,
        "A dot in the supplied name should only match a literal dot");
    checkPolicy("validateProperty", function () { return null; },
        { givenName: "A.B", password: "A.B_4284" }, false,
        "A password containing the literal supplied name should fail validation");
    checkPolicy("validateProperty", function () { return null; },
        { givenName: "A.B", password: "a.b_4284" }, true,
        "The name comparison should remain case-sensitive");

    function checkPolicy(action, readPolicyResource, content, expected, message) {
        var request = {
                method: "action",
                action: action,
                resourcePath: "managed/user/example",
                content: content
            },
            resources = [{
                resource: "managed/user/*",
                properties: [{
                    name: "password",
                    policies: [{ policyId: "cannot-contain-others", params: { disallowedFields: ["givenName"] } }]
                }]
            }],
            openidm = {
                read: function (path) {
                    if (path === "config/managed") {
                        return { objects: [] };
                    }
                    if (readPolicyResource) {
                        throw new Error("Validation must use the caller's read permissions");
                    }
                    return { givenName: "Morgan" };
                },
                isEncrypted: function () { return false; }
            },
            result;
        result = eval(source);
        if (result.result !== expected) {
            throw new Error(message);
        }
    }
};
