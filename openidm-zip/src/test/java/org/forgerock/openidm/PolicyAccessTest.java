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
package org.forgerock.openidm;

import static org.apache.commons.lang3.reflect.FieldUtils.writeField;
import static org.apache.commons.lang3.reflect.MethodUtils.invokeMethod;
import static org.forgerock.http.routing.RoutingMode.STARTS_WITH;
import static org.forgerock.json.JsonValue.field;
import static org.forgerock.json.JsonValue.json;
import static org.forgerock.json.JsonValue.object;
import static org.forgerock.json.resource.Filters.conditionalFilter;
import static org.forgerock.json.resource.Requests.newActionRequest;
import static org.forgerock.json.resource.Requests.newCreateRequest;
import static org.forgerock.json.resource.Resources.newInternalConnectionFactory;
import static org.forgerock.json.resource.Router.uriTemplate;
import static org.forgerock.openidm.script.ResourceFunctions.newReadFunction;
import static org.forgerock.openidm.util.JsonUtil.parseURL;
import static org.forgerock.script.javascript.RhinoScriptEngineFactory.LANGUAGE_NAME;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.net.URL;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.tuple.Pair;
import org.forgerock.json.JsonPointer;
import org.forgerock.json.JsonValue;
import org.forgerock.json.resource.Connection;
import org.forgerock.json.resource.FilterChain;
import org.forgerock.json.resource.MemoryBackend;
import org.forgerock.json.resource.ResourceException;
import org.forgerock.json.resource.Router;
import org.forgerock.openidm.filter.ScriptedFilter;
import org.forgerock.openidm.policy.PolicyService;
import org.forgerock.openidm.router.impl.JsonResourceRouterService;
import org.forgerock.openidm.script.ScriptedRequestHandler;
import org.forgerock.openidm.util.ContextUtil;
import org.forgerock.script.ScriptName;
import org.forgerock.script.javascript.RhinoScriptEngineFactory;
import org.forgerock.script.registry.ScriptRegistryImpl;
import org.forgerock.script.scope.Function;
import org.forgerock.script.source.DirectoryContainer;
import org.forgerock.services.context.ClientContext;
import org.forgerock.services.context.Context;
import org.forgerock.services.context.RootContext;
import org.forgerock.services.context.SecurityContext;
import org.osgi.service.component.ComponentContext;
import org.testng.annotations.Test;

public class PolicyAccessTest {
    @Test
    public void passwordValidationUsesOnlyReadableProfileAttributes() throws Exception {
        Router router = new Router();
        router.addRoute(uriTemplate("managed/user"), new MemoryBackend());
        router.addRoute(uriTemplate("config"), new MemoryBackend());

        ScriptRegistryImpl scripts = new ScriptRegistryImpl(Map.of(), List.of(new RhinoScriptEngineFactory()), null);
        URL policyScript = getClass().getResource("/bin/defaults/script/policy.js");
        scripts.addSourceUnit(new DirectoryContainer("defaults", policyScript.toURI().resolve(".").toURL()));
        scripts.addSourceUnit(new DirectoryContainer("libraries", getClass().getResource("/scriptLibs/")));
        Path projectDirectory = Path.of(getClass().getResource("/script/access.js").toURI()).getParent().getParent();
        scripts.put("identityServer", Map.of(
                "getProjectLocation", (Function<String>) (scope, callback, args) -> projectDirectory.toString()));

        ScriptedFilter accessFilter = new ScriptedFilter(
                Pair.of(new JsonPointer(), scripts.takeScript(new ScriptName("router-authz.js", LANGUAGE_NAME))),
                null, null);
        FilterChain filteredRouter = new FilterChain(router,
                conditionalFilter((context, request) -> ContextUtil.isExternal(context), accessFilter));

        JsonResourceRouterService connections = new JsonResourceRouterService();
        writeField(connections, "external", newInternalConnectionFactory(filteredRouter), true);
        invokeMethod(connections, true, "activate", new Object[] {null}, new Class<?>[] {ComponentContext.class});
        scripts.put("openidm", Map.of(
                "read", newReadFunction(connections),
                "isEncrypted", (Function<Boolean>) (scope, callback, args) -> false));

        PolicyService policy = new PolicyService();
        writeField(policy, "configuration", parseURL(getClass().getResource("/conf/policy.json")), true);
        writeField(policy, "connectionFactory", connections, true);
        router.addRoute(STARTS_WITH, uriTemplate("policy"),
                new ScriptedRequestHandler(scripts.takeScript(new ScriptName("policy.js", LANGUAGE_NAME)), policy));

        Context root = new RootContext();
        try (Connection internal = connections.getConnection();
             Connection external = connections.getExternalConnection()) {
            internal.create(root, newCreateRequest("config", "managed",
                    parseURL(getClass().getResource("/conf/managed.json"))));
            internal.create(root, newCreateRequest("managed/user", "profile-owner",
                    json(object(field("givenName", "Morgan")))));

            JsonValue denied = validatePassword(external, "another-user");
            assertTrue(denied.get("result").asBoolean(), "Validation should use the supplied password alone");
            assertTrue(denied.get("failedPolicyRequirements").asList().isEmpty());

            JsonValue allowed = validatePassword(external, "profile-owner");
            assertFalse(allowed.get("result").asBoolean(), "Validation should use the readable profile");
            JsonValue failure = allowed.get("failedPolicyRequirements").get(0);
            assertEquals(failure.get("property").asString(), "password");
            assertEquals(failure.get("policyRequirements").get(0).get("policyRequirement").asString(),
                    "CANNOT_CONTAIN_OTHERS");
        }
    }

    private JsonValue validatePassword(Connection connection, String caller) throws ResourceException {
        Context security = new SecurityContext(new RootContext(), caller, Map.of(
                SecurityContext.AUTHZID_ID, caller,
                SecurityContext.AUTHZID_COMPONENT, "managed/user",
                SecurityContext.AUTHZID_ROLES, List.of("openidm-authorized")));
        Context context = ClientContext.buildExternalClientContext(security).build();
        return connection.action(context, newActionRequest("policy/managed/user/profile-owner", "validateProperty")
                .setContent(json(object(field("password", "Morgan_4284")))))
                .getJsonContent();
    }
}
