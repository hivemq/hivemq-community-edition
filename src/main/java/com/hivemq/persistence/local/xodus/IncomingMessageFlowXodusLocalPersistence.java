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

import com.hivemq.bootstrap.ioc.lazysingleton.LazySingleton;
import com.hivemq.configuration.service.InternalConfigurations;
import com.hivemq.extension.sdk.api.annotations.NotNull;
import com.hivemq.extension.sdk.api.annotations.Nullable;
import com.hivemq.mqtt.message.MessageWithID;
import com.hivemq.mqtt.message.publish.PUBLISH;
import com.hivemq.mqtt.message.pubrel.PUBREL;
import com.hivemq.persistence.PersistenceStartup;
import com.hivemq.persistence.clientqueue.ClientQueuePersistenceSerializer;
import com.hivemq.persistence.local.IncomingMessageFlowLocalPersistence;
import com.hivemq.persistence.local.xodus.bucket.Bucket;
import com.hivemq.util.Bytes;
import com.hivemq.util.LocalPersistenceFileUtil;
import jetbrains.exodus.ByteIterable;
import jetbrains.exodus.env.Cursor;
import jetbrains.exodus.env.StoreConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.PostConstruct;
import javax.inject.Inject;
import java.nio.charset.StandardCharsets;

import static com.hivemq.persistence.local.xodus.XodusUtils.byteIterableToBytes;
import static com.hivemq.persistence.local.xodus.XodusUtils.bytesToByteIterable;

/**
 * File based implementation of the incoming message flow persistence. The state is stored for each bucket in its own
 * Xodus environment, so that inbound QoS 1 and QoS 2 message flows can survive a broker restart.
 */
@LazySingleton
public class IncomingMessageFlowXodusLocalPersistence extends XodusLocalPersistence
        implements IncomingMessageFlowLocalPersistence {

    private static final Logger log = LoggerFactory.getLogger(IncomingMessageFlowXodusLocalPersistence.class);
    public static final String PERSISTENCE_NAME = "incoming_message_flows";
    public static final String PERSISTENCE_VERSION = "040500";
    private final @NotNull ClientQueuePersistenceSerializer serializer = new ClientQueuePersistenceSerializer();

    @Inject
    public IncomingMessageFlowXodusLocalPersistence(
            final @NotNull LocalPersistenceFileUtil localPersistenceFileUtil,
            final @NotNull EnvironmentUtil environmentUtil,
            final @NotNull PersistenceStartup persistenceStartup) {
        super(environmentUtil,
                localPersistenceFileUtil,
                persistenceStartup,
                InternalConfigurations.PERSISTENCE_BUCKET_COUNT.get(),
                true);
    }

    @Override
    protected @NotNull String getName() {
        return PERSISTENCE_NAME;
    }

    @Override
    protected @NotNull String getVersion() {
        return PERSISTENCE_VERSION;
    }

    @Override
    protected @NotNull StoreConfig getStoreConfig() {
        return StoreConfig.WITHOUT_DUPLICATES;
    }

    @Override
    protected @NotNull Logger getLogger() {
        return log;
    }

    @PostConstruct
    protected void postConstruct() {
        super.postConstruct();
    }

    @Override
    public void init() {
        // nothing to prepare
    }

    @Override
    public void closeDB() {
        super.closeDB();
    }

    @Override
    public @Nullable MessageWithID get(final @NotNull String client, final int messageId) {
        if (stopped.get()) {
            return null;
        }
        final Bucket bucket = getBucket(client);
        return bucket.getEnvironment().computeInReadonlyTransaction(txn -> {
            final ByteIterable value = bucket.getStore().get(txn, serializeKey(client, messageId));
            if (value == null) {
                return null;
            }
            return serializer.deserializeValue(value);
        });
    }

    @Override
    public void addOrReplace(final @NotNull String client, final int messageId, final @NotNull MessageWithID message) {
        if (stopped.get()) {
            return;
        }
        final Bucket bucket = getBucket(client);
        final ByteIterable key = serializeKey(client, messageId);
        final ByteIterable value = serializeValue(messageId, message);
        bucket.getEnvironment().executeInExclusiveTransaction(txn -> bucket.getStore().put(txn, key, value));
    }

    @Override
    public void remove(final @NotNull String client, final int messageId) {
        if (stopped.get()) {
            return;
        }
        final Bucket bucket = getBucket(client);
        final ByteIterable key = serializeKey(client, messageId);
        bucket.getEnvironment().executeInExclusiveTransaction(txn -> bucket.getStore().delete(txn, key));
    }

    @Override
    public void delete(final @NotNull String client) {
        if (stopped.get()) {
            return;
        }
        final Bucket bucket = getBucket(client);
        final byte[] prefix = serializeClientPrefix(client);
        final ByteIterable prefixIterable = bytesToByteIterable(prefix);
        bucket.getEnvironment().executeInExclusiveTransaction(txn -> {
            try (final Cursor cursor = bucket.getStore().openCursor(txn)) {
                if (cursor.getSearchKeyRange(prefixIterable) == null) {
                    return;
                }
                while (startsWith(cursor.getKey(), prefix)) {
                    cursor.deleteCurrent();
                    if (!cursor.getNext()) {
                        break;
                    }
                }
            }
        });
    }

    private static boolean startsWith(final @NotNull ByteIterable key, final byte @NotNull [] prefix) {
        if (key.getLength() < prefix.length) {
            return false;
        }
        final byte[] keyBytes = byteIterableToBytes(key);
        for (int i = 0; i < prefix.length; i++) {
            if (keyBytes[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private @NotNull ByteIterable serializeValue(final int messageId, final @NotNull MessageWithID message) {
        if (message instanceof PUBLISH) {
            final PUBLISH publish = (PUBLISH) message;
            final ByteIterable serialized = serializer.serializePublishWithoutPacketId(publish, publish.isRetain());
            return serializer.serializeAndSetPacketId(serialized, messageId);
        }
        if (message instanceof PUBREL) {
            return serializer.serializePubRel((PUBREL) message, false);
        }
        throw new IllegalArgumentException(
                "Incoming message flow persistence can only store PUBLISH or PUBREL messages");
    }

    private static @NotNull ByteIterable serializeKey(final @NotNull String client, final int messageId) {
        final byte[] clientBytes = client.getBytes(StandardCharsets.UTF_8);
        final byte[] result = new byte[Integer.BYTES + clientBytes.length + Integer.BYTES];
        Bytes.copyIntToByteArray(clientBytes.length, result, 0);
        System.arraycopy(clientBytes, 0, result, Integer.BYTES, clientBytes.length);
        Bytes.copyIntToByteArray(messageId, result, Integer.BYTES + clientBytes.length);
        return bytesToByteIterable(result);
    }

    private static byte @NotNull [] serializeClientPrefix(final @NotNull String client) {
        final byte[] clientBytes = client.getBytes(StandardCharsets.UTF_8);
        final byte[] result = new byte[Integer.BYTES + clientBytes.length];
        Bytes.copyIntToByteArray(clientBytes.length, result, 0);
        System.arraycopy(clientBytes, 0, result, Integer.BYTES, clientBytes.length);
        return result;
    }
}
