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
package org.forgerock.openidm.bin.defaults.script;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.forgerock.json.JsonValue;
import org.forgerock.script.Script;
import org.forgerock.script.ScriptName;
import org.forgerock.script.javascript.RhinoScriptEngineFactory;
import org.forgerock.script.registry.ScriptRegistryImpl;
import org.forgerock.script.scope.Function;
import org.forgerock.script.source.DirectoryContainer;
import org.forgerock.services.context.RootContext;
import org.testng.annotations.Test;

public class SocialSecurityContextTest {

    private static final String LANGUAGE = RhinoScriptEngineFactory.LANGUAGE_NAME;

    @Test
    public void addsProtectedAttributesFromTheManagedUserSchema() throws Exception {
        JsonValue authorization = augmentSecurityContext(Map.of("_id", "user", "accountStatus", "active"));

        assertThat(authorization.get("protectedAttributeList").asList(String.class)).containsExactly("password");
    }

    @Test
    public void combinesJavaBackedRolesAsAFlatListWithoutDuplicates() throws Exception {
        JsonValue authorization = augmentSecurityContext(Map.of(
                "_id", "user", "accountStatus", "active", "authzRoles", List.of(
                        Map.of("_ref", "internal/role/openidm-authorized"),
                        Map.of("_ref", "internal/role/example-role"))));

        assertThat(authorization.get("roles").asList(String.class))
                .containsExactly("openidm-authorized", "example-role");
    }

    private JsonValue augmentSecurityContext(Map<String, Object> managedUser) throws Exception {
        ScriptRegistryImpl registry = new ScriptRegistryImpl(Map.of(), List.of(new RhinoScriptEngineFactory()), null);
        URL source = getClass().getResource("/bin/defaults/script/auth/populateAsManagedUserFromRelationship.js");
        registry.addSourceUnit(new DirectoryContainer("defaults", source.toURI().resolve("../").toURL()));
        registry.addSourceUnit(new DirectoryContainer("libraries", getClass().getResource("/scriptLibs/")));

        Map<String, Object> resources = Map.of(
                "managed/provider/profile", Map.of("user", Map.of("_ref", "managed/user/user")),
                "managed/user/user", managedUser,
                "config/managed", Map.of("objects", List.of(Map.of("name", "user", "schema",
                        Map.of("properties", Map.of("password", Map.of("isProtected", true),
                                "displayName", Map.of("isProtected", false)))))));
        Function<Object> read = (scope, callback, arguments) -> resources.get(arguments[0]);
        Script script = registry.takeScript(new ScriptName("auth/populateAsManagedUserFromRelationship", LANGUAGE))
                .getScript(new RootContext());
        script.put("openidm", Map.of("read", read));
        script.put("security", new HashMap<>(Map.of("authenticationId", "profile", "authorization", Map.of(
                "id", "profile", "component", "managed/provider", "moduleId", "OPENID_CONNECT",
                "roles", List.of("openidm-authorized")))));

        return new JsonValue(script.eval()).get("authorization");
    }
}
