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
 * Copyright 2027 3A Systems, LLC.
 */
package org.forgerock.openidm.managed;

import static org.apache.commons.lang3.reflect.FieldUtils.writeField;
import static org.forgerock.http.routing.RoutingMode.STARTS_WITH;
import static org.forgerock.json.JsonValue.field;
import static org.forgerock.json.JsonValue.json;
import static org.forgerock.json.JsonValue.object;
import static org.forgerock.json.resource.PatchOperation.add;
import static org.forgerock.json.resource.PatchOperation.move;
import static org.forgerock.json.resource.Requests.newCreateRequest;
import static org.forgerock.json.resource.Requests.newPatchRequest;
import static org.forgerock.json.resource.Requests.newReadRequest;
import static org.forgerock.json.resource.Resources.newInternalConnectionFactory;
import static org.forgerock.json.resource.Router.uriTemplate;
import static org.forgerock.openidm.script.ResourceFunctions.newReadFunction;
import static org.forgerock.openidm.util.JsonUtil.parseURL;
import static org.forgerock.script.javascript.RhinoScriptEngineFactory.LANGUAGE_NAME;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.forgerock.json.JsonValue;
import org.forgerock.json.resource.Connection;
import org.forgerock.json.resource.ForbiddenException;
import org.forgerock.json.resource.MemoryBackend;
import org.forgerock.json.resource.PatchOperation;
import org.forgerock.json.resource.ResourceException;
import org.forgerock.json.resource.Router;
import org.forgerock.openidm.audit.util.NullActivityLogger;
import org.forgerock.openidm.crypto.impl.CryptoServiceImpl;
import org.forgerock.openidm.policy.PolicyService;
import org.forgerock.openidm.router.impl.JsonResourceRouterService;
import org.forgerock.openidm.script.ScriptedRequestHandler;
import org.forgerock.script.ScriptName;
import org.forgerock.script.javascript.RhinoScriptEngineFactory;
import org.forgerock.script.registry.ScriptRegistryImpl;
import org.forgerock.script.scope.Function;
import org.forgerock.script.source.DirectoryContainer;
import org.forgerock.services.context.RootContext;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

public class ManagedPatchPolicyTest {
    private final RootContext context = new RootContext();
    private Connection connection;
    private String revision;

    @BeforeMethod
    public void createUser() throws Exception {
        Router router = new Router();
        router.addRoute(uriTemplate("repo/managed/user"), new MemoryBackend());
        router.addRoute(uriTemplate("config"), new MemoryBackend());
        JsonResourceRouterService connections = new JsonResourceRouterService();
        writeField(connections, "internal", newInternalConnectionFactory(router), true);
        connection = connections.getConnection();

        ScriptRegistryImpl scripts = new ScriptRegistryImpl(Map.of(), List.of(new RhinoScriptEngineFactory()), null);
        URL policyScript = getClass().getResource("/bin/defaults/script/policy.js");
        scripts.addSourceUnit(new DirectoryContainer("defaults", policyScript.toURI().resolve(".").toURL()));
        scripts.addSourceUnit(new DirectoryContainer("libraries", getClass().getResource("/scriptLibs/")));
        scripts.put("openidm", Map.of("read", newReadFunction(connections),
                "isEncrypted", (Function<Boolean>) (scope, callback, args) -> false));
        PolicyService policy = new PolicyService();
        writeField(policy, "configuration", parseURL(getClass().getResource("/conf/policy.json")), true);
        router.addRoute(STARTS_WITH, uriTemplate("policy"),
                new ScriptedRequestHandler(scripts.takeScript(new ScriptName("policy.js", LANGUAGE_NAME)), policy));

        // Let policy.js read the shipped schema without running unrelated user lifecycle scripts.
        connection.create(context, newCreateRequest("config", "managed",
                parseURL(getClass().getResource("/conf/managed.json"))));
        router.addRoute(uriTemplate("managed/user"), new ManagedObjectSet(scripts,
                new CryptoServiceImpl(null, JsonValue::copy), new AtomicReference<>(), connections,
                json(object(field("name", "user"), field("schema", object()))), new NullActivityLogger()));
        revision = connection.create(context, newCreateRequest("managed/user", "1", json(object(
                field("userName", "jsmith"), field("givenName", "John"), field("sn", "Smith"),
                field("mail", "john@example.org"), field("city", "London"))))).getRevision();
    }

    @AfterMethod
    public void closeConnection() {
        connection.close();
    }

    @Test
    public void movingRequiredPropertyRejectsWholePatch() throws Exception {
        assertPatchRejectedForMissingGivenName(move("/givenName", "/displayName"));
    }

    @Test
    public void passwordValidationCannotMaskMissingGivenName() throws Exception {
        assertPatchRejectedForMissingGivenName(move("/givenName", "/displayName"), add("/password", "Sample_4284"));
    }

    @Test
    public void passwordChangeAllowsRestoringGivenNameInSamePatch() throws Exception {
        patch(move("/givenName", "/displayName"), add("/password", "Sample_4284"), add("/givenName", "Jane"));

        JsonValue stored = storedUser();
        assertEquals(stored.get("givenName").asString(), "Jane");
        assertEquals(stored.get("displayName").asString(), "John");
        assertTrue(stored.isDefined("password"));
        assertEquals(stored.get("_rev").asString(), "1");
    }

    @Test
    public void moveCanRestoreRequiredPropertyInSamePatch() throws Exception {
        patch(move("/givenName", "/displayName"), add("/givenName", "Jane"));

        JsonValue stored = storedUser();
        assertEquals(stored.get("givenName").asString(), "Jane");
        assertEquals(stored.get("displayName").asString(), "John");
        assertEquals(stored.get("_rev").asString(), "1");
    }

    @Test
    public void moveValidatesRestoredValue() throws Exception {
        ForbiddenException error = expectThrows(ForbiddenException.class,
                () -> patch(move("/givenName", "/displayName"), add("/givenName", 42)));

        assertFailure(error, "givenName", "VALID_TYPE");
    }

    @Test
    public void chainedMovesReportOnlyTheMissingSource() throws Exception {
        ForbiddenException error = expectThrows(ForbiddenException.class,
                () -> patch(move("/givenName", "/displayName"), move("/sn", "/givenName")));

        assertFailure(error, "sn", "REQUIRED");
    }

    @Test
    public void requiredSourceIsCheckedAfterOptionalSource() throws Exception {
        assertPatchRejectedForMissingGivenName(move("/city", "/postalAddress"), move("/givenName", "/displayName"));
    }

    @Test
    public void movingOptionalPropertyRemovesSource() throws Exception {
        patch(move("/city", "/displayName"));

        JsonValue stored = storedUser();
        assertFalse(stored.isDefined("city"));
        assertEquals(stored.get("displayName").asString(), "London");
        assertEquals(stored.get("_rev").asString(), "1");
    }

    @Test
    public void moveStillValidatesDestination() throws Exception {
        ForbiddenException error = expectThrows(ForbiddenException.class,
                () -> patch(move("/city", "/telephoneNumber")));

        assertFailure(error, "telephoneNumber", "MATCH_REGEXP");
    }

    private void assertPatchRejectedForMissingGivenName(PatchOperation... operations) throws ResourceException {
        JsonValue before = storedUser().copy();
        ForbiddenException error = expectThrows(ForbiddenException.class, () -> patch(operations));

        assertEquals(error.getCode(), 403);
        assertFailure(error, "givenName", "REQUIRED");
        assertEquals(storedUser().asMap(), before.asMap());
    }

    private void patch(PatchOperation... operations) throws ResourceException {
        connection.patch(context, newPatchRequest("managed/user/1", operations).setRevision(revision));
    }

    private JsonValue storedUser() throws ResourceException {
        return connection.read(context, newReadRequest("repo/managed/user/1")).getContent();
    }

    private void assertFailure(ForbiddenException error, String property, String requirement) {
        JsonValue failures = error.getDetail().get("failedPolicyRequirements");
        assertEquals(failures.size(), 1, failures.toString());
        JsonValue failure = failures.get(0);
        assertEquals(failure.get("property").asString(), property);
        assertEquals(failure.get("policyRequirements").get(0).get("policyRequirement").asString(), requirement);
    }
}
