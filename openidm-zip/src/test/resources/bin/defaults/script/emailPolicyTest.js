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
 * Tests against the validEmailAddressFormat policy of policy.js.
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
    testAcceptsAddresses();
    testRejectsMalformedAddresses();
    testRejectsTextAroundAnAddress();
    testRejectsEmptyDomainLabels();
    testCapsTheLengthAtTheRfc5321Limit();
    testAcceptsEmptyValueWhenNotRequired();
    testRejectsEmptyValueWhenRequired();
    testIsNotQuadraticInTheLengthOfTheValue();
    testPatternIsLinearWithoutTheCap();
};

/**
 * Ordinary addresses pass, including dotted local parts, sub-domains, upper case and non-ASCII.
 */
function testAcceptsAddresses() {
    [
        "a@b.c",
        "john.doe+tag@sub.example.co.uk",
        "Ab@EXAMPLE.COM",
        "a.b@c.d.e",
        "иван@пример.рф"
    ].forEach(function (mail) {
        assertAccepted(checkMail(mail), JSON.stringify(mail));
    });
}

/**
 * Values that the previous pattern already rejected are still rejected.
 */
function testRejectsMalformedAddresses() {
    [
        "abc",
        "a@b",
        "a@b.",
        "@b.c",
        "a@.c"
    ].forEach(function (mail) {
        assertRejected(checkMail(mail), JSON.stringify(mail));
    });
}

/**
 * The pattern is anchored: an address embedded in other text, a second "@" or whitespace no longer
 * passes, as it did with the unanchored /.+@.+\..+/.
 */
function testRejectsTextAroundAnAddress() {
    [
        "John Doe <j@d.io>",
        "x a@b.c y",
        "a@b@c.d",
        "a@b.c\n",
        "a b@c.d"
    ].forEach(function (mail) {
        assertRejected(checkMail(mail), JSON.stringify(mail));
    });
}

/**
 * The domain cannot start or end with a dot or contain consecutive dots.
 */
function testRejectsEmptyDomainLabels() {
    [
        "a@.b.c",
        "a@b..c",
        "a@b.c."
    ].forEach(function (mail) {
        assertRejected(checkMail(mail), JSON.stringify(mail));
    });
}

/**
 * An address of 254 characters passes and one of 255 does not.
 */
function testCapsTheLengthAtTheRfc5321Limit() {
    var domain = "@example.com";

    assertAccepted(checkMail(repeat("a", 254 - domain.length) + domain), "a 254-character address");
    assertRejected(checkMail(repeat("a", 255 - domain.length) + domain), "a 255-character address");
}

/**
 * An empty value is left to the "required" policy, as before.
 */
function testAcceptsEmptyValueWhenNotRequired() {
    assertAccepted(checkMail(""), "an empty value of an optional property");
}

function testRejectsEmptyValueWhenRequired() {
    var failures = policyImpl.validEmailAddressFormat.call(
            { "failedPolicyRequirements": [ { "policyRequirement": "REQUIRED" } ] },
            { "mail": "" }, "", undefined, "mail");

    assertRejected(failures, "an empty value of a required property");
}

/**
 * Regression test for GHSA-hvf6-f983-5qc7: the value comes from the caller and nothing else caps
 * its length. The unanchored /.+@.+\..+/ restarted at every offset and read to the end of the value
 * each time, so a value of N characters without "@" cost O(N^2): seconds at a few tens of
 * kilobytes. A pattern that is merely anchored, /^[^@\s]+@[^@\s]+\.[^@\s]+$/, is quadratic as well
 * on "a@" followed by N dots and "@", since every dot is a candidate for the split point.
 */
function testIsNotQuadraticInTheLengthOfTheValue() {
    // Every value here is over the 254-character cap, so this times the shipped function as a
    // whole, cap first; testPatternIsLinearWithoutTheCap times the pattern on its own
    var budgetMillis = 2000,
        length = 32000;

    [
        repeat("a", length),
        repeat("a", length / 2) + "@" + repeat("a", length / 2),
        "a@" + repeat(".", length) + "@"
    ].forEach(function (mail) {
        var started = java.lang.System.currentTimeMillis(),
            failures = checkMail(mail),
            elapsed = java.lang.System.currentTimeMillis() - started;

        assertRejected(failures, "a " + mail.length + "-character value");
        assert(elapsed < budgetMillis,
            "validEmailAddressFormat took " + elapsed + "ms for a " + mail.length
            + "-character value, over the " + budgetMillis + "ms budget; the email address check "
            + "is no longer linear in the length of the value");
    });
}

/**
 * The cap rejects the values above before the pattern runs, so this times a copy of the shipped
 * function with the cap lifted: the pattern on its own must stay linear. The function is copied
 * from its source rather than the pattern being exposed, since clientValidation sends only the
 * function's own source to the browser. Tens of seconds for the third value against the merely
 * anchored pattern, or against one that adds a lookahead for the dot; a few milliseconds here.
 */
function testPatternIsLinearWithoutTheCap() {
    var budgetMillis = 2000,
        length = 32000,
        source = policyImpl.validEmailAddressFormat.toString(),
        uncapped,
        longAddress = repeat("a", 300) + "@example.com";

    assert(source.indexOf("maxLength = 254") !== -1, "no maxLength = 254 in " + source);
    uncapped = eval("(" + source.replace("maxLength = 254", "maxLength = Infinity") + ")");

    // The copy accepts what only the cap rejects, so the cap is really lifted
    assertAccepted(checkMailWith(uncapped, longAddress),
        "a " + longAddress.length + "-character address without the cap");

    [
        repeat("a", length),
        repeat("a", length / 2) + "@" + repeat("a", length / 2),
        "a@" + repeat(".", length) + "@"
    ].forEach(function (mail) {
        var started = java.lang.System.currentTimeMillis(),
            failures = checkMailWith(uncapped, mail),
            elapsed = java.lang.System.currentTimeMillis() - started;

        assertRejected(failures, "a " + mail.length + "-character value without the cap");
        assert(elapsed < budgetMillis,
            "the email address pattern took " + elapsed + "ms for a " + mail.length
            + "-character value without the cap, over the " + budgetMillis + "ms budget; the "
            + "pattern is no longer linear in the length of the value");
    });
}

/**
 * Runs the validEmailAddressFormat policy the way conf/managed.json configures it for the mail
 * property, which is optional.
 */
function checkMail(mail) {
    return checkMailWith(policyImpl.validEmailAddressFormat, mail);
}

function checkMailWith(policy, mail) {
    return policy.call(
        { "failedPolicyRequirements": [] },
        { "mail": mail },
        mail,
        undefined,
        "mail");
}

function assertAccepted(failures, description) {
    assert(failures.length === 0,
        "expected no failure for " + description + ", got " + failures.length);
}

function assertRejected(failures, description) {
    assert(failures.length === 1,
        "expected one failure for " + description + ", got " + failures.length);
    assert(failures[0].policyRequirement === "VALID_EMAIL_ADDRESS_FORMAT",
        "expected VALID_EMAIL_ADDRESS_FORMAT for " + description + ", got " + failures[0].policyRequirement);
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
