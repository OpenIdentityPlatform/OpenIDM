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
import org.forgerock.json.resource.RequestHandler;
import org.forgerock.json.resource.Requests;
import org.forgerock.json.resource.ResourceException;
import org.forgerock.json.resource.ResourceResponse;
import org.forgerock.json.resource.UpdateRequest;
import org.forgerock.services.context.Context;
import org.forgerock.util.promise.Promise;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Wraps a self-service process handler and drops {@code idpData} from the request before the
 * process sees it.
 *
 * <p>The only legitimate source of {@code idpData} is
 * {@link org.forgerock.openidm.selfservice.stage.SocialUserDetailsStage}, which builds it from the
 * identity provider response and keeps it in the process state - it overwrites whatever the request
 * carried anyway. A self-service request, on the other hand, is made by an anonymous caller, and its
 * {@code idpData} ends up in the managed user that the process creates, where the onCreate and
 * onUpdate hooks turn every entry into a social profile object of the caller's choosing.
 */
class SelfServiceInputSanitizer implements RequestHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(SelfServiceInputSanitizer.class);

    /** The property no self-service request may carry. */
    private static final String IDP_DATA = "idpData";

    private final RequestHandler delegate;

    SelfServiceInputSanitizer(final RequestHandler delegate) {
        this.delegate = delegate;
    }

    @Override
    public Promise<ActionResponse, ResourceException> handleAction(final Context context,
            final ActionRequest request) {
        final JsonValue content = request.getContent();
        if (content == null || content.isNull() || !containsIdpData(content)) {
            return delegate.handleAction(context, request);
        }

        LOGGER.warn("Discarding idpData supplied with a self-service request; identity provider data "
                + "is only accepted from the identity provider itself");
        final JsonValue sanitized = content.copy();
        removeIdpData(sanitized);
        return delegate.handleAction(context, Requests.copyOfActionRequest(request).setContent(sanitized));
    }

    /**
     * Tells whether {@code idpData} appears anywhere in the given value. The shape of the input
     * belongs to the configured stages, so every level is looked at rather than a fixed path.
     *
     * @param value the value to inspect
     * @return {@code true} when at least one {@code idpData} property is present
     */
    private static boolean containsIdpData(final JsonValue value) {
        if (value.isMap() && value.isDefined(IDP_DATA)) {
            return true;
        }
        if (value.isMap() || value.isList()) {
            for (final JsonValue child : value) {
                if (containsIdpData(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Removes every {@code idpData} property from the given value.
     *
     * @param value the value to strip, modified in place
     */
    private static void removeIdpData(final JsonValue value) {
        if (value.isMap()) {
            value.remove(IDP_DATA);
        }
        if (value.isMap() || value.isList()) {
            for (final JsonValue child : value) {
                removeIdpData(child);
            }
        }
    }

    @Override
    public Promise<ResourceResponse, ResourceException> handleCreate(final Context context,
            final CreateRequest request) {
        return delegate.handleCreate(context, request);
    }

    @Override
    public Promise<ResourceResponse, ResourceException> handleDelete(final Context context,
            final DeleteRequest request) {
        return delegate.handleDelete(context, request);
    }

    @Override
    public Promise<ResourceResponse, ResourceException> handlePatch(final Context context,
            final PatchRequest request) {
        return delegate.handlePatch(context, request);
    }

    @Override
    public Promise<QueryResponse, ResourceException> handleQuery(final Context context,
            final QueryRequest request, final QueryResourceHandler handler) {
        return delegate.handleQuery(context, request, handler);
    }

    @Override
    public Promise<ResourceResponse, ResourceException> handleRead(final Context context,
            final ReadRequest request) {
        return delegate.handleRead(context, request);
    }

    @Override
    public Promise<ResourceResponse, ResourceException> handleUpdate(final Context context,
            final UpdateRequest request) {
        return delegate.handleUpdate(context, request);
    }
}
