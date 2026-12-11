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

package org.forgerock.openidm.selfservice.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.forgerock.json.JsonValue.array;
import static org.forgerock.json.JsonValue.field;
import static org.forgerock.json.JsonValue.json;
import static org.forgerock.json.JsonValue.object;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.forgerock.json.JsonValue;
import org.forgerock.json.resource.ActionRequest;
import org.forgerock.json.resource.ActionResponse;
import org.forgerock.json.resource.CreateRequest;
import org.forgerock.json.resource.DeleteRequest;
import org.forgerock.json.resource.PatchRequest;
import org.forgerock.json.resource.QueryRequest;
import org.forgerock.json.resource.QueryResourceHandler;
import org.forgerock.json.resource.QueryResponse;
import org.forgerock.json.resource.ReadRequest;
import org.forgerock.json.resource.Requests;
import org.forgerock.json.resource.RequestHandler;
import org.forgerock.json.resource.ResourceException;
import org.forgerock.json.resource.ResourceResponse;
import org.forgerock.json.resource.Responses;
import org.forgerock.json.resource.UpdateRequest;
import org.forgerock.services.context.Context;
import org.forgerock.services.context.RootContext;
import org.forgerock.util.promise.Promise;
import org.forgerock.util.promise.Promises;
import org.testng.annotations.Test;

/**
 * Tests that a self-service request cannot carry idpData into the process.
 */
public class SelfServiceInputSanitizerTest {

    @Test
    public void shouldRemoveIdpDataFromTheUserObject() throws Exception {
        final CapturingHandler delegate = new CapturingHandler();
        final JsonValue rawProfile = json(object(
                field("userName", "forged01"),
                field("authzRoles", array(object(field("_ref", "repo/internal/role/openidm-admin"))))));
        final JsonValue idpData = json(object(
                field("user", object(
                        field("subject", "forged-01"),
                        field("rawProfile", rawProfile.getObject())))));
        final ActionRequest request = submitRequirements(json(object(
                field("user", object(
                        field("userName", "canary01"),
                        field("mail", "canary01@example.com"),
                        field("idpData", idpData.getObject()))))));

        final ActionResponse response =
                new SelfServiceInputSanitizer(delegate).handleAction(new RootContext(), request).getOrThrow();

        // the rebuilt request is the same action, and the process answers the caller directly
        assertThat(delegate.request.getAction()).isEqualTo("submitRequirements");
        assertThat(response).isSameAs(delegate.response);
        final JsonValue user = delegate.request.getContent().get("input").get("user");
        assertThat(user.isDefined("idpData")).isFalse();
        assertThat(user.get("userName").asString()).isEqualTo("canary01");
        assertThat(user.get("mail").asString()).isEqualTo("canary01@example.com");
        // the sanitizer works on a copy; the caller's own request must come back untouched
        assertThat(request.getContent().get("input").get("user").isDefined("idpData")).isTrue();
    }

    @Test
    public void shouldRemoveIdpDataWhereverItAppears() throws Exception {
        final CapturingHandler delegate = new CapturingHandler();
        final JsonValue topLevel = json(object(field("google", object(field("subject", "google-42")))));
        final JsonValue inList = json(object(
                field("idpData", object(field("google", object(field("subject", "google-43")))))));
        final ActionRequest request = submitRequirements(json(object(
                field("idpData", topLevel.getObject()),
                field("users", array(inList.getObject())))));

        new SelfServiceInputSanitizer(delegate).handleAction(new RootContext(), request);

        final JsonValue input = delegate.request.getContent().get("input");
        assertThat(input.isDefined("idpData")).isFalse();
        assertThat(input.get("users").get(0).isDefined("idpData")).isFalse();
    }

    @Test
    public void shouldRemoveIdpDataFoundOnlyInsideAList() throws Exception {
        final CapturingHandler delegate = new CapturingHandler();
        final JsonValue inList = json(object(
                field("idpData", object(field("user", object(field("subject", "forged-01")))))));
        final ActionRequest request = submitRequirements(json(object(
                field("users", array(inList.getObject())))));

        new SelfServiceInputSanitizer(delegate).handleAction(new RootContext(), request);

        final JsonValue users = delegate.request.getContent().get("input").get("users");
        assertThat(users.get(0).isDefined("idpData")).isFalse();
    }

    @Test
    public void shouldLeaveARequestWithoutIdpDataUntouched() throws Exception {
        final CapturingHandler delegate = new CapturingHandler();
        final ActionRequest request = submitRequirements(json(object(
                field("user", object(field("userName", "canary01"))))));

        final ActionResponse response =
                new SelfServiceInputSanitizer(delegate).handleAction(new RootContext(), request).getOrThrow();

        assertThat(delegate.request).isSameAs(request);
        assertThat(response).isSameAs(delegate.response);
    }

    @Test
    public void shouldPassEveryOtherRequestThroughToTheProcessService() throws Exception {
        final RequestHandler delegate = mock(RequestHandler.class);
        final Context context = new RootContext();
        final SelfServiceInputSanitizer sanitizer = new SelfServiceInputSanitizer(delegate);
        final Promise<ResourceResponse, ResourceException> resource =
                Promises.newResultPromise(Responses.newResourceResponse(null, null, json(object())));
        final Promise<QueryResponse, ResourceException> query =
                Promises.newResultPromise(Responses.newQueryResponse());

        // the initial read of every self-service process goes through here
        final ReadRequest read = Requests.newReadRequest("");
        when(delegate.handleRead(context, read)).thenReturn(resource);
        assertThat(sanitizer.handleRead(context, read)).isSameAs(resource);

        final CreateRequest create = Requests.newCreateRequest("", json(object()));
        when(delegate.handleCreate(context, create)).thenReturn(resource);
        assertThat(sanitizer.handleCreate(context, create)).isSameAs(resource);

        final DeleteRequest delete = Requests.newDeleteRequest("");
        when(delegate.handleDelete(context, delete)).thenReturn(resource);
        assertThat(sanitizer.handleDelete(context, delete)).isSameAs(resource);

        final PatchRequest patch = Requests.newPatchRequest("");
        when(delegate.handlePatch(context, patch)).thenReturn(resource);
        assertThat(sanitizer.handlePatch(context, patch)).isSameAs(resource);

        final UpdateRequest update = Requests.newUpdateRequest("", json(object()));
        when(delegate.handleUpdate(context, update)).thenReturn(resource);
        assertThat(sanitizer.handleUpdate(context, update)).isSameAs(resource);

        final QueryRequest queryRequest = Requests.newQueryRequest("");
        final QueryResourceHandler handler = mock(QueryResourceHandler.class);
        when(delegate.handleQuery(context, queryRequest, handler)).thenReturn(query);
        assertThat(sanitizer.handleQuery(context, queryRequest, handler)).isSameAs(query);
    }

    private static ActionRequest submitRequirements(final JsonValue input) {
        return Requests.newActionRequest("", "submitRequirements")
                .setContent(json(object(field("input", input.getObject()))));
    }

    /** Records the request the sanitizer passed on, and answers it with a response of its own. */
    private static final class CapturingHandler implements RequestHandler {

        private final ActionResponse response = Responses.newActionResponse(json(object()));

        private ActionRequest request;

        @Override
        public Promise<ActionResponse, ResourceException> handleAction(final Context context,
                final ActionRequest request) {
            this.request = request;
            return Promises.newResultPromise(response);
        }

        @Override
        public Promise<ResourceResponse, ResourceException> handleCreate(final Context context,
                final CreateRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Promise<ResourceResponse, ResourceException> handleDelete(final Context context,
                final DeleteRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Promise<ResourceResponse, ResourceException> handlePatch(final Context context,
                final PatchRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Promise<QueryResponse, ResourceException> handleQuery(final Context context,
                final QueryRequest request, final QueryResourceHandler handler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Promise<ResourceResponse, ResourceException> handleRead(final Context context,
                final ReadRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Promise<ResourceResponse, ResourceException> handleUpdate(final Context context,
                final UpdateRequest request) {
            throw new UnsupportedOperationException();
        }
    }
}
