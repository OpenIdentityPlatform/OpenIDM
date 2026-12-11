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

/*global require, exports, java, eval */

/**
 * Tests against policy.js.
 *
 * Currently, only the cannotContainOthers policy is tested.
 *
 * policy.js is a script rather than a CommonJS module - it ends with a call to
 * policyProcessor.processRequest() - so it cannot simply be require()d. It is instead evaluated
 * here against the minimal "request" and "resources" stubs that turn that trailing call into a
 * no-op, which leaves policyImpl in scope for direct testing.
 */
var request = { "method": "read", "resourcePath": null },
    resources = [];

eval(readClasspathResource("bin/defaults/script/policy.js"));

exports.test = function () {
    testDetectsLiteralContainment();
    testDetectsContainmentAtStart();
    testDetectsContainmentAtEnd();
    testDetectsContainmentAfterPartialMatch();
    testEmptyDisallowedFieldStillFails();
    testAllowsUnrelatedValue();
    testComparisonIsCaseSensitive();
    testIgnoresNonStringDisallowedField();
    testDoesNotInterpretDisallowedFieldAsRegExp();
    testToleratesRegExpSyntaxInDisallowedField();
    testIsNotVulnerableToCatastrophicBacktracking();
    testIsLinearInTheLengthOfBothValues();
};

/**
 * A password that literally contains the user name violates the policy.
 */
function testDetectsLiteralContainment() {
    var failures = checkPassword("jsmith", "Xjsmith1");

    assert(failures.length === 1,
        "expected one failure for a password containing the user name, got " + failures.length);
    assert(failures[0].policyRequirement === "CANNOT_CONTAIN_OTHERS",
        "expected CANNOT_CONTAIN_OTHERS, got " + failures[0].policyRequirement);
    assert(failures[0].params.disallowedFields === "userName",
        "expected the failure to name userName, got " + failures[0].params.disallowedFields);
}

/**
 * A password that starts with the user name violates the policy: the match is at index 0, which an
 * off-by-one would let through in the most common case.
 */
function testDetectsContainmentAtStart() {
    var failures = checkPassword("jsmith", "jsmith123");

    assert(failures.length === 1,
        "expected one failure for a password starting with the user name, got " + failures.length);
    assert(failures[0].policyRequirement === "CANNOT_CONTAIN_OTHERS",
        "expected CANNOT_CONTAIN_OTHERS, got " + failures[0].policyRequirement);
}

/**
 * A password that ends with the user name violates the policy: the match completes on the last
 * character of the password.
 */
function testDetectsContainmentAtEnd() {
    var failures = checkPassword("jsmith", "Passw0rdjsmith");

    assert(failures.length === 1,
        "expected one failure for a password ending with the user name, got " + failures.length);
}

/**
 * A partial match that breaks off must not skip an occurrence starting inside it: "aab" is
 * contained in "Xaaab1", although the first attempt matches "aa" and then fails on "a".
 */
function testDetectsContainmentAfterPartialMatch() {
    var failures = checkPassword("aab", "Xaaab1");

    assert(failures.length === 1,
        "expected one failure for a password containing the user name after a partial match, got "
        + failures.length);
}

/**
 * An empty disallowed field is contained in every password, as it was with value.match("").
 */
function testEmptyDisallowedFieldStillFails() {
    var failures = checkPassword("", "Passw0rd");

    assert(failures.length === 1,
        "expected one failure for an empty user name, got " + failures.length);
}

/**
 * A password unrelated to the user name passes.
 */
function testAllowsUnrelatedValue() {
    assertAccepted(checkPassword("jsmith", "Passw0rd"), "an unrelated password");
}

/**
 * The comparison is case-sensitive.
 */
function testComparisonIsCaseSensitive() {
    assertAccepted(checkPassword("jsmith", "JSMITH1x"),
        "a password containing the user name only when case is folded");
}

/**
 * Only string fields are checked: a numeric user name of 123 does not reject "Passw0rd123".
 */
function testIgnoresNonStringDisallowedField() {
    assertAccepted(checkPassword(123, "Passw0rd123"), "a numeric user name");
}

/**
 * The disallowed field is a literal, not a pattern: "a.c" is not contained in "abc".
 */
function testDoesNotInterpretDisallowedFieldAsRegExp() {
    assertAccepted(checkPassword("a.c", "abc1X"), "a password matched only by treating the field as a regexp");
}

/**
 * A disallowed field that is not a valid regular expression must not raise an error.
 */
function testToleratesRegExpSyntaxInDisallowedField() {
    assertAccepted(checkPassword("(", "Passw0rd"), "a user name that is an unterminated group");
}

/**
 * Regression test for GHSA-f44v-5pj6-2r98: the caller must not be able to supply the pattern as
 * well as the subject. Evaluating "(a+)+$" against a near-miss string takes time exponential in
 * the length of that string once the field is compiled into a RegExp, so an unbounded runtime
 * here - not a wrong result - is the failure this guards against.
 */
function testIsNotVulnerableToCatastrophicBacktracking() {
    // ~8s against the pattern-compiling implementation, ~1ms against this one
    var budgetMillis = 2000,
        nearMiss = repeat("a", 22) + "X",
        started = java.lang.System.currentTimeMillis(),
        failures = checkPassword("(a+)+$", nearMiss),
        elapsed = java.lang.System.currentTimeMillis() - started;

    assertAccepted(failures, "a password not literally containing the user name");
    assert(elapsed < budgetMillis,
        "cannotContainOthers took " + elapsed + "ms for a " + nearMiss.length
        + "-character value, over the " + budgetMillis + "ms budget; the disallowed field is "
        + "being compiled into a regular expression again");
}

/**
 * Regression test for GHSA-f44v-5pj6-2r98: both values come from the caller, so the literal search
 * must stay linear in their lengths. A naive scan (String.prototype.indexOf) compares almost the
 * whole user name at every position of the password here, O(n * m), which a single anonymous
 * request of a few hundred kilobytes turns into seconds of CPU.
 *
 * The growth rate is asserted rather than a wall-clock budget: multiplying both lengths by 8 costs
 * about 8x for a linear search and about 64x for a quadratic one, whatever the speed of the machine,
 * and a vectorised String.indexOf may stay under a fixed budget on one runner while taking seconds
 * on another.
 */
function testIsLinearInTheLengthOfBothValues() {
    var maxGrowth = 20,
        small,
        large,
        growth;

    timeNearMiss(12500); // warm up
    small = timeNearMiss(12500);
    large = timeNearMiss(100000);
    growth = large / Math.max(small, 1);

    assert(growth < maxGrowth,
        "cannotContainOthers took " + Math.round(large / 1e6) + "ms at 8x the input of a "
        + Math.round(small / 1e6) + "ms run, a " + growth.toFixed(1) + "x growth over the " + maxGrowth
        + "x limit; the literal search is no longer linear");
}

/**
 * Checks a password of 2 * m repeated characters against a disallowed field of m - 1 of the same
 * characters plus one different one, the worst case of a naive scan, and returns the nanoseconds
 * the check took.
 */
function timeNearMiss(m) {
    var userName = repeat("a", m - 1) + "b",
        password = repeat("a", 2 * m),
        started = java.lang.System.nanoTime(),
        failures = checkPassword(userName, password),
        elapsed = java.lang.System.nanoTime() - started;

    assertAccepted(failures, "a password not containing the near-miss user name");
    return elapsed;
}

/**
 * Runs the cannotContainOthers policy the way conf/managed.json configures it for the password
 * property, with userName as the single disallowed field.
 */
function checkPassword(userName, password) {
    return policyImpl.cannotContainOthers(
        { "userName": userName, "password": password },
        password,
        { "disallowedFields": ["userName"] },
        "password");
}

function assertAccepted(failures, description) {
    assert(failures.length === 0,
        "expected no failure for " + description + ", got " + failures.length);
}

function assert(condition, message) {
    if (!condition) {
        throw { "message": message };
    }
}

function repeat(character, times) {
    var value = "",
        i;

    for (i = 0; i < times; i++) {
        value += character;
    }
    return value;
}

function readClasspathResource(path) {
    var stream = openClasspathResource(path),
        scanner;

    if (stream === null) {
        throw { "message": "cannot find " + path + " on the classpath" };
    }
    try {
        scanner = new java.util.Scanner(stream, "UTF-8").useDelimiter("\\A");
        return scanner.hasNext() ? String(scanner.next()) : "";
    } finally {
        stream.close();
    }
}

/**
 * The test classpath is reachable through the context class loader under Surefire; the loader that
 * supplied Rhino itself is the fallback for runners that do not set one.
 */
function openClasspathResource(path) {
    var stream = null,
        contextClassLoader = java.lang.Thread.currentThread().getContextClassLoader();

    if (contextClassLoader !== null) {
        stream = contextClassLoader.getResourceAsStream(path);
    }
    if (stream === null) {
        stream = java.lang.Class.forName("org.mozilla.javascript.Context").getResourceAsStream("/" + path);
    }
    return stream;
}
