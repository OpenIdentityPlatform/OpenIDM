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
package org.forgerock.openidm.policy;

import static org.forgerock.json.JsonValue.array;
import static org.forgerock.json.JsonValue.field;
import static org.forgerock.json.JsonValue.json;
import static org.forgerock.json.JsonValue.object;
import static org.forgerock.json.resource.Requests.newActionRequest;
import static org.forgerock.json.resource.Responses.newResourceResponse;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;

import javax.script.Bindings;
import javax.script.SimpleBindings;

import org.forgerock.json.JsonValue;
import org.forgerock.json.resource.Connection;
import org.forgerock.json.resource.ForbiddenException;
import org.forgerock.json.resource.NotFoundException;
import org.forgerock.json.resource.ReadRequest;
import org.forgerock.json.resource.ResourceException;
import org.forgerock.openidm.router.IDMConnectionFactory;
import org.forgerock.script.scope.Function;
import org.forgerock.services.context.ClientContext;
import org.forgerock.services.context.Context;
import org.forgerock.services.context.RootContext;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.Spy;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class PolicyServiceTest {
    @Mock
    private IDMConnectionFactory connectionFactory;
    @Mock
    private Connection connection;
    @Spy
    private JsonValue configuration = json(object(field("resources", array())));
    @InjectMocks
    private PolicyService service = new PolicyService();

    @BeforeMethod
    public void setUp() throws ResourceException {
        MockitoAnnotations.initMocks(this);
        when(connectionFactory.getExternalConnection()).thenReturn(connection);
    }

    @Test
    public void readsPolicyResourceAsCaller() throws Exception {
        Context caller = ClientContext.buildExternalClientContext(new RootContext()).build();
        JsonValue profile = json(object(field("givenName", "Morgan")));
        when(connection.read(same(caller), any(ReadRequest.class)))
                .thenReturn(newResourceResponse("example", "1", profile));

        assertEquals(readPolicyResource(caller), profile);

        ArgumentCaptor<ReadRequest> request = ArgumentCaptor.forClass(ReadRequest.class);
        verify(connection).read(same(caller), request.capture());
        assertEquals(request.getValue().getResourcePath(), "managed/user/example");
    }

    @DataProvider
    public Object[][] unavailableResources() {
        return new Object[][] {{new ForbiddenException()}, {new NotFoundException()}};
    }

    @Test(dataProvider = "unavailableResources")
    public void omitsUnreadablePolicyResource(ResourceException failure) throws Exception {
        Context caller = ClientContext.buildExternalClientContext(new RootContext()).build();
        when(connection.read(same(caller), any(ReadRequest.class))).thenThrow(failure);

        assertNull(readPolicyResource(caller));
    }

    @Test
    public void keepsInternalPolicyResourceLookup() throws Exception {
        Context caller = ClientContext.newInternalClientContext(new RootContext());

        assertFalse(policyBindings(caller).containsKey("readPolicyResource"));
    }

    private Object readPolicyResource(Context caller) throws Exception {
        Function<?> reader = (Function<?>) policyBindings(caller).get("readPolicyResource");
        assertNotNull(reader);
        return reader.call(null, null);
    }

    private Bindings policyBindings(Context caller) throws ResourceException {
        Bindings bindings = new SimpleBindings();
        service.handleAction(caller, newActionRequest("managed/user/example", "validateObject"), bindings);
        return bindings;
    }
}
