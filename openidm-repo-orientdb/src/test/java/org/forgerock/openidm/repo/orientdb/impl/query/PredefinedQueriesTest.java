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
package org.forgerock.openidm.repo.orientdb.impl.query;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;

import com.orientechnologies.orient.core.db.document.ODatabaseDocumentTx;
import com.orientechnologies.orient.core.metadata.schema.OClass;
import com.orientechnologies.orient.core.metadata.schema.OType;
import com.orientechnologies.orient.core.record.impl.ODocument;
import org.forgerock.json.resource.ResourceException;
import org.forgerock.openidm.repo.orientdb.impl.DocumentUtil;
import org.testng.annotations.Test;

public class PredefinedQueriesTest {

    @Test
    public void findsRecordWithApostropheInId() throws ResourceException {
        ODatabaseDocumentTx database = new ODatabaseDocumentTx("memory:predefined-queries-test").create();
        try {
            OClass userClass = database.getMetadata().getSchema().createClass("managed_user");
            userClass.createProperty(DocumentUtil.ORIENTDB_PRIMARY_KEY, OType.STRING)
                    .createIndex(OClass.INDEX_TYPE.UNIQUE);

            String id = "customer-O'Connor";
            ODocument saved = database.newInstance("managed_user");
            saved.field(DocumentUtil.ORIENTDB_PRIMARY_KEY, id);
            database.save(saved);

            ODocument found = new PredefinedQueries().getByID(id, "managed/user", database);

            assertNotNull(found);
            assertEquals(found.getIdentity(), saved.getIdentity());
        } finally {
            database.drop();
        }
    }
}
