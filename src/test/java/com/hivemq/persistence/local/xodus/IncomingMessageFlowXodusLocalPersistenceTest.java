/*
 * Copyright 2019-present HiveMQ GmbH
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hivemq.persistence.local.xodus;

import com.hivemq.configuration.service.InternalConfigurations;
import com.hivemq.extension.sdk.api.annotations.NotNull;
import com.hivemq.mqtt.message.MessageWithID;
import com.hivemq.mqtt.message.QoS;
import com.hivemq.mqtt.message.publish.PUBLISH;
import com.hivemq.mqtt.message.publish.PUBLISHFactory;
import com.hivemq.mqtt.message.pubrel.PUBREL;
import com.hivemq.persistence.PersistenceStartup;
import com.hivemq.util.LocalPersistenceFileUtil;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class IncomingMessageFlowXodusLocalPersistenceTest {

    private static final int BUCKET_COUNT = 4;
    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();
    private final @NotNull LocalPersistenceFileUtil localPersistenceFileUtil = mock();
    private PersistenceStartup persistenceStartup;
    private IncomingMessageFlowXodusLocalPersistence persistence;
    private File persistenceFolder;

    @Before
    public void setUp() throws Exception {
        InternalConfigurations.PERSISTENCE_CLOSE_RETRIES.set(3);
        InternalConfigurations.PERSISTENCE_CLOSE_RETRY_INTERVAL_MSEC.set(5);
        InternalConfigurations.PERSISTENCE_BUCKET_COUNT.set(BUCKET_COUNT);
        persistenceFolder = temporaryFolder.newFolder();
        when(localPersistenceFileUtil.getVersionedLocalPersistenceFolder(anyString(), anyString()))
                .thenReturn(persistenceFolder);
        persistenceStartup = new PersistenceStartup();
        persistence = new IncomingMessageFlowXodusLocalPersistence(localPersistenceFileUtil,
                new EnvironmentUtil(),
                persistenceStartup);
        persistence.start();
    }

    @After
    public void tearDown() throws Exception {
        persistence.closeDB();
        persistenceStartup.finish();
    }

    @Test
    public void test_store_and_get_publish() {
        final PUBLISH publish = createPublish("topic1", 42);
        persistence.addOrReplace("client", 42, publish);

        final MessageWithID result = persistence.get("client", 42);
        assertNotNull(result);
        assertTrue(result instanceof PUBLISH);
        final PUBLISH restored = (PUBLISH) result;
        assertEquals("topic1", restored.getTopic());
        assertEquals(QoS.EXACTLY_ONCE, restored.getQoS());
        assertEquals(42, restored.getPacketIdentifier());
    }

    @Test
    public void test_store_and_get_pubrel() {
        persistence.addOrReplace("client", 7, new PUBREL(7));

        final MessageWithID result = persistence.get("client", 7);
        assertNotNull(result);
        assertTrue(result instanceof PUBREL);
        assertEquals(7, result.getPacketIdentifier());
    }

    @Test
    public void test_remove() {
        persistence.addOrReplace("client", 1, createPublish("topic", 1));
        persistence.remove("client", 1);
        assertNull(persistence.get("client", 1));
    }

    @Test
    public void test_delete_removes_only_entries_of_client() {
        persistence.addOrReplace("client", 1, createPublish("topic1", 1));
        persistence.addOrReplace("client", 2, new PUBREL(2));
        persistence.addOrReplace("client2", 1, createPublish("topic2", 1));
        persistence.addOrReplace("cli", 1, createPublish("topic3", 1));

        persistence.delete("client");

        assertNull(persistence.get("client", 1));
        assertNull(persistence.get("client", 2));
        assertNotNull(persistence.get("client2", 1));
        assertNotNull(persistence.get("cli", 1));
    }

    @Test
    public void test_message_flow_survives_restart() throws Exception {
        persistence.addOrReplace("client", 99, createPublish("persisted/topic", 99));
        persistence.closeDB();
        persistenceStartup.finish();

        persistenceStartup = new PersistenceStartup();
        persistence = new IncomingMessageFlowXodusLocalPersistence(localPersistenceFileUtil,
                new EnvironmentUtil(),
                persistenceStartup);
        persistence.start();

        final MessageWithID result = persistence.get("client", 99);
        assertNotNull(result);
        assertTrue(result instanceof PUBLISH);
        assertEquals("persisted/topic", ((PUBLISH) result).getTopic());
        assertEquals(99, result.getPacketIdentifier());
    }

    private static PUBLISH createPublish(final String topic, final int packetId) {
        return new PUBLISHFactory.Mqtt3Builder().withHivemqId("hivemqId")
                .withMessageExpiryInterval(PUBLISH.MESSAGE_EXPIRY_INTERVAL_MAX)
                .withTopic(topic)
                .withQoS(QoS.EXACTLY_ONCE)
                .withOnwardQos(QoS.EXACTLY_ONCE)
                .withPacketIdentifier(packetId)
                .withPayload("payload".getBytes())
                .build();
    }
}
