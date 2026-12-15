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
package com.hivemq.codec.decoder;

import com.hivemq.bootstrap.ClientConnectionContext;
import com.hivemq.configuration.service.FullConfigurationService;
import com.hivemq.configuration.service.RestrictionsConfigurationService;
import com.hivemq.extension.sdk.api.annotations.NotNull;
import com.hivemq.mqtt.message.ProtocolVersion;
import com.hivemq.mqtt.message.disconnect.DISCONNECT;
import com.hivemq.mqtt.message.reason.Mqtt5DisconnectReasonCode;
import com.hivemq.mqtt.message.subscribe.SUBSCRIBE;
import com.hivemq.mqtt.message.unsubscribe.UNSUBSCRIBE;
import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.After;
import org.junit.Test;
import util.DummyClientConnection;
import util.TestConfigurationBootstrap;
import util.TestMqttDecoder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The topic-filter limit of SUBSCRIBE and UNSUBSCRIBE (restriction {@code max-topic-filters-per-packet}) in the four
 * decoders that read filters until the packet ends. Each filter on the wire here is 4 bytes (SUBSCRIBE) or 3 bytes
 * (UNSUBSCRIBE), so a packet within any packet-size limit can carry far more filters than the limit allows.
 */
public class TopicFilterCountDecoderTest {

    private enum Shape {
        MQTT5_SUBSCRIBE(ProtocolVersion.MQTTv5, true),
        MQTT5_UNSUBSCRIBE(ProtocolVersion.MQTTv5, false),
        MQTT3_SUBSCRIBE(ProtocolVersion.MQTTv3_1_1, true),
        MQTT3_UNSUBSCRIBE(ProtocolVersion.MQTTv3_1_1, false);

        final @NotNull ProtocolVersion protocolVersion;
        final boolean subscribe;

        Shape(final @NotNull ProtocolVersion protocolVersion, final boolean subscribe) {
            this.protocolVersion = protocolVersion;
            this.subscribe = subscribe;
        }
    }

    private EmbeddedChannel channel;

    @After
    public void tearDown() {
        if (channel != null) {
            channel.close();
        }
    }

    @Test
    public void at_the_limit_the_packet_is_decoded() {
        for (final Shape shape : Shape.values()) {
            createChannel(shape.protocolVersion, 5);

            channel.writeInbound(encode(shape, 5));

            assertEquals(shape.name(), 5, decodedFilterCount(shape));
            assertTrue(shape.name(), channel.isActive());
        }
    }

    @Test
    public void one_filter_over_the_limit_disconnects_without_decoding() {
        for (final Shape shape : Shape.values()) {
            createChannel(shape.protocolVersion, 5);

            channel.writeInbound(encode(shape, 6));

            assertRefused(shape);
        }
    }

    @Test
    public void default_limit_is_10000() {
        for (final Shape shape : Shape.values()) {
            createChannel(shape.protocolVersion,
                    RestrictionsConfigurationService.MAX_TOPIC_FILTERS_PER_PACKET_DEFAULT);
            channel.writeInbound(encode(shape, 10_000));
            assertEquals(shape.name(), 10_000, decodedFilterCount(shape));

            createChannel(shape.protocolVersion,
                    RestrictionsConfigurationService.MAX_TOPIC_FILTERS_PER_PACKET_DEFAULT);
            channel.writeInbound(encode(shape, 10_001));
            assertRefused(shape);
        }
    }

    @Test
    public void unlimited_decodes_more_than_the_default_limit() {
        for (final Shape shape : Shape.values()) {
            createChannel(shape.protocolVersion, RestrictionsConfigurationService.UNLIMITED_TOPIC_FILTERS_PER_PACKET);

            channel.writeInbound(encode(shape, 20_000));

            assertEquals(shape.name(), 20_000, decodedFilterCount(shape));
            assertTrue(shape.name(), channel.isActive());
        }
    }

    @Test
    public void subscribe_with_200000_filters_is_refused() {
        createChannel(ProtocolVersion.MQTTv5, RestrictionsConfigurationService.MAX_TOPIC_FILTERS_PER_PACKET_DEFAULT);

        channel.writeInbound(encode(Shape.MQTT5_SUBSCRIBE, 200_000));

        assertRefused(Shape.MQTT5_SUBSCRIBE);
    }

    private void createChannel(final @NotNull ProtocolVersion protocolVersion, final int limit) {
        if (channel != null) {
            channel.close();
        }
        final FullConfigurationService config = new TestConfigurationBootstrap().getFullConfigurationService();
        config.restrictionsConfiguration().setMaxTopicFiltersPerPacket(limit);
        channel = new EmbeddedChannel(TestMqttDecoder.create(config));
        final ClientConnectionContext clientConnection = new DummyClientConnection(channel, null);
        clientConnection.setProtocolVersion(protocolVersion);
        channel.attr(ClientConnectionContext.CHANNEL_ATTRIBUTE_NAME).set(clientConnection);
    }

    private int decodedFilterCount(final @NotNull Shape shape) {
        if (shape.subscribe) {
            final SUBSCRIBE subscribe = channel.readInbound();
            assertNotNull(shape.name(), subscribe);
            return subscribe.getTopics().size();
        }
        final UNSUBSCRIBE unsubscribe = channel.readInbound();
        assertNotNull(shape.name(), unsubscribe);
        return unsubscribe.getTopics().size();
    }

    private void assertRefused(final @NotNull Shape shape) {
        assertNull(shape.name(), channel.readInbound());
        channel.runPendingTasks();
        if (shape.protocolVersion == ProtocolVersion.MQTTv5) {
            final DISCONNECT disconnect = channel.readOutbound();
            assertNotNull(shape.name(), disconnect);
            assertEquals(shape.name(), Mqtt5DisconnectReasonCode.QUOTA_EXCEEDED, disconnect.getReasonCode());
        } else {
            assertNull(shape.name(), channel.readOutbound());
        }
        assertFalse(shape.name(), channel.isActive());
    }

    private @NotNull ByteBuf encode(final @NotNull Shape shape, final int filters) {
        final boolean mqtt5 = shape.protocolVersion == ProtocolVersion.MQTTv5;
        // each filter: 2-byte length, the one-byte filter 'a', and for SUBSCRIBE one options/QoS byte
        final int perFilter = shape.subscribe ? 4 : 3;
        final int remainingLength = 2 + (mqtt5 ? 1 : 0) + filters * perFilter;
        final ByteBuf buf = channel.alloc().buffer();
        buf.writeByte(shape.subscribe ? 0b1000_0010 : 0b1010_0010);
        writeVariableByteInteger(buf, remainingLength);
        buf.writeShort(1); // packet identifier
        if (mqtt5) {
            buf.writeByte(0); // properties length
        }
        for (int i = 0; i < filters; i++) {
            buf.writeShort(1);
            buf.writeByte('a');
            if (shape.subscribe) {
                buf.writeByte(0); // QoS 0
            }
        }
        return buf;
    }

    private static void writeVariableByteInteger(final @NotNull ByteBuf buf, final int value) {
        int remaining = value;
        do {
            int encodedByte = remaining % 128;
            remaining /= 128;
            if (remaining > 0) {
                encodedByte |= 0x80;
            }
            buf.writeByte(encodedByte);
        } while (remaining > 0);
    }
}
