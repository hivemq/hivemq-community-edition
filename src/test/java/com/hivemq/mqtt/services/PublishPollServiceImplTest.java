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
package com.hivemq.mqtt.services;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.primitives.ImmutableIntArray;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.SettableFuture;
import com.hivemq.bootstrap.ClientConnection;
import com.hivemq.bootstrap.ClientConnectionContext;
import com.hivemq.bootstrap.ClientState;
import com.hivemq.configuration.service.InternalConfigurations;
import com.hivemq.extension.sdk.api.annotations.NotNull;
import com.hivemq.mqtt.handler.publish.PublishFlowHandler;
import com.hivemq.mqtt.handler.publish.PublishFlushHandler;
import com.hivemq.mqtt.handler.publish.PublishStatus;
import com.hivemq.mqtt.message.QoS;
import com.hivemq.mqtt.message.dropping.MessageDroppedService;
import com.hivemq.mqtt.message.pool.FreePacketIdRanges;
import com.hivemq.mqtt.message.pool.exception.MessageIdUnavailableException;
import com.hivemq.mqtt.message.pool.exception.NoMessageIdAvailableException;
import com.hivemq.mqtt.message.publish.PUBLISH;
import com.hivemq.mqtt.message.publish.PublishWithFuture;
import com.hivemq.mqtt.message.publish.PubrelWithFuture;
import com.hivemq.mqtt.message.pubrel.PUBREL;
import com.hivemq.mqtt.message.subscribe.Topic;
import com.hivemq.mqtt.topic.SubscriberWithQoS;
import com.hivemq.mqtt.topic.SubscriptionFlag;
import com.hivemq.persistence.ProducerQueues;
import com.hivemq.persistence.SingleWriterService;
import com.hivemq.persistence.clientqueue.ClientQueuePersistence;
import com.hivemq.persistence.clientsession.ClientSessionSubscriptionPersistence;
import com.hivemq.persistence.clientsession.SharedSubscriptionService;
import com.hivemq.persistence.clientsession.Subscription;
import com.hivemq.persistence.connection.ConnectionPersistence;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.util.Attribute;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import util.DummyClientConnection;
import util.TestMessageUtil;
import util.TestSingleWriterFactory;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
public class PublishPollServiceImplTest {

    private @NotNull FreePacketIdRanges freePacketIdRanges;
    private @NotNull ClientQueuePersistence clientQueuePersistence;
    private @NotNull ConnectionPersistence connectionPersistence;
    private @NotNull Channel channel;
    private @NotNull ChannelPipeline pipeline;
    private @NotNull SharedSubscriptionService sharedSubscriptionService;
    private @NotNull PublishFlushHandler publishFlushHandler;
    private @NotNull PublishPollService publishPollService;
    private @NotNull SingleWriterService singleWriterService;
    private @NotNull ClientSessionSubscriptionPersistence clientSessionSubscriptionPersistence;
    private @NotNull ClientConnection clientConnection;
    @Before
    public void setUp() throws Exception {
        freePacketIdRanges = mock(FreePacketIdRanges.class);
        clientQueuePersistence = mock(ClientQueuePersistence.class);
        connectionPersistence = mock(ConnectionPersistence.class);
        channel = mock(Channel.class);
        pipeline = mock(ChannelPipeline.class);
        final MessageDroppedService messageDroppedService = mock(MessageDroppedService.class);
        sharedSubscriptionService = mock(SharedSubscriptionService.class);
        publishFlushHandler = mock(PublishFlushHandler.class);
        clientSessionSubscriptionPersistence = mock(ClientSessionSubscriptionPersistence.class);
        when(channel.pipeline()).thenReturn(pipeline);
        clientConnection = spy(new DummyClientConnection(channel, publishFlushHandler));
        clientConnection.proposeClientState(ClientState.AUTHENTICATED);
        when(clientConnection.getFreePacketIdRanges()).thenReturn(freePacketIdRanges);
        when(connectionPersistence.get(anyString())).thenReturn(clientConnection);
        final Attribute<ClientConnectionContext> clientConnectionAttribute = mock(Attribute.class);
        when(channel.attr(ClientConnectionContext.CHANNEL_ATTRIBUTE_NAME)).thenReturn(clientConnectionAttribute);
        when(clientConnectionAttribute.get()).thenReturn(clientConnection);
        when(channel.writeAndFlush(any())).thenReturn(mock(ChannelFuture.class));
        InternalConfigurations.PUBLISH_POLL_BATCH_SIZE = 50;
        InternalConfigurations.MAX_INFLIGHT_WINDOW_SIZE_MESSAGES = 50;
        singleWriterService = TestSingleWriterFactory.defaultSingleWriter();
        publishPollService = new PublishPollServiceImpl(clientQueuePersistence,
                connectionPersistence,
                messageDroppedService,
                sharedSubscriptionService,
                singleWriterService,
                clientSessionSubscriptionPersistence);
    }

    @After
    public void tearDown() throws Exception {
        singleWriterService.stop();
    }

    @Test
    public void test_new_messages() throws NoMessageIdAvailableException {
        when(freePacketIdRanges.takeNextId()).thenReturn(1);
        when(clientQueuePersistence.readNew(eq("client"), eq(false), any(ImmutableIntArray.class), anyLong()))
                .thenReturn(Futures.immediateFuture(ImmutableList.of(createPublish(), createPublish())));
        when(channel.isActive()).thenReturn(true);
        clientConnection.setInFlightMessageCount(new AtomicInteger(0));
        publishPollService.pollNewMessages("client");
        verify(freePacketIdRanges, times(48)).returnId(anyInt());
        verify(publishFlushHandler, times(1)).sendPublishes(any(List.class));
    }

    @Test
    public void test_new_messages_inflight_batch_size() throws NoMessageIdAvailableException {
        InternalConfigurations.PUBLISH_POLL_BATCH_SIZE = 1;
        clientConnection.setClientReceiveMaximum(10);
        when(freePacketIdRanges.takeNextId()).thenReturn(1);
        when(clientQueuePersistence.readNew(eq("client"), eq(false), any(ImmutableIntArray.class), anyLong()))
                .thenReturn(Futures.immediateFuture(ImmutableList.of(createPublish())));
        when(channel.isActive()).thenReturn(true);
        clientConnection.setInFlightMessageCount(new AtomicInteger(0));
        clientConnection.setInFlightMessagesSent(true);
        publishPollService.pollNewMessages("client");
        verify(freePacketIdRanges, times(9)).returnId(anyInt()); // 10 messages are polled because the client receive
                                                                 // max is 10
        verify(publishFlushHandler, times(1)).sendPublishes(any(List.class));
    }

    @Test
    public void test_new_messages_channel_inactive() throws NoMessageIdAvailableException {
        when(freePacketIdRanges.takeNextId()).thenReturn(1);
        when(clientQueuePersistence.readNew(eq("client"), eq(false), any(ImmutableIntArray.class), anyLong()))
                .thenReturn(Futures.immediateFuture(ImmutableList.of(createPublish())));
        when(channel.isActive()).thenReturn(false);
        clientConnection.setInFlightMessageCount(new AtomicInteger(0));
        clientConnection.setInFlightMessagesSent(true);
        publishPollService.pollNewMessages("client");
        final ArgumentCaptor<List<PublishWithFuture>> argumentCaptor = ArgumentCaptor.forClass(List.class);
        verify(publishFlushHandler, times(1)).sendPublishes(argumentCaptor.capture());
        argumentCaptor.getValue().getFirst().getFuture().set(PublishStatus.NOT_CONNECTED);
        verify(freePacketIdRanges, times(50)).returnId(anyInt()); // The id must be returned
    }

    @Test
    public void test_inflight_messages() throws MessageIdUnavailableException {
        when(clientQueuePersistence.readInflight(eq("client"), anyLong(), anyInt()))
                .thenReturn(Futures.immediateFuture(ImmutableList.of(createPublish(), new PUBREL(2))));
        when(channel.isActive()).thenReturn(true);
        when(channel.newPromise()).thenReturn(mock(ChannelPromise.class));
        clientConnection.setInFlightMessageCount(new AtomicInteger(0));
        publishPollService.pollInflightMessages("client", channel);
        verify(freePacketIdRanges, times(2)).takeSpecificId(anyInt());
        verify(publishFlushHandler, times(1)).sendPublishes(any(List.class));
        verify(channel).writeAndFlush(any(PubrelWithFuture.class));
    }

    @Test
    public void test_inflight_messages_packet_id_not_available() throws MessageIdUnavailableException {
        when(clientQueuePersistence.readInflight(eq("client"), anyLong(), anyInt()))
                .thenReturn(Futures.immediateFuture(ImmutableList.of(createPublish())));
        when(channel.isActive()).thenReturn(true);
        clientConnection.setInFlightMessageCount(new AtomicInteger(0));
        publishPollService.pollInflightMessages("client", channel);
        verify(freePacketIdRanges, times(1)).takeSpecificId(anyInt());
        verify(publishFlushHandler, times(1)).sendPublishes(any(List.class));
    }

    @Test
    public void test_inflight_messages_empty() throws MessageIdUnavailableException {
        clientConnection.setInFlightMessagesSent(true);
        when(clientQueuePersistence.readInflight(eq("client"), anyLong(), anyInt()))
                .thenReturn(Futures.immediateFuture(ImmutableList.of()));
        publishPollService.pollInflightMessages("client", channel);
        verify(freePacketIdRanges, never()).takeSpecificId(anyInt());
    }

    @Test
    public void test_poll_shared_publishes() throws NoMessageIdAvailableException {
        final PublishFlowHandler pubflishFlowHandler = mock(PublishFlowHandler.class);
        final byte flags = SubscriptionFlag.getDefaultFlags(true, false, false);
        when(sharedSubscriptionService.getSharedSubscriber(anyString())).thenReturn(ImmutableSet
                .of(new SubscriberWithQoS("client1", 2, flags, 1), new SubscriberWithQoS("client2", 2, flags, 2)));
        when(connectionPersistence.get("client1")).thenReturn(clientConnection);
        when(connectionPersistence.get("client2")).thenReturn(null);
        when(clientQueuePersistence.readShared(eq("group/topic"), anyInt(), anyLong()))
                .thenReturn(Futures.immediateFuture(ImmutableList
                        .of(createPublish(), createPublish(), TestMessageUtil.createMqtt3Publish(QoS.AT_MOST_ONCE))));
        when(freePacketIdRanges.takeNextId()).thenReturn(2).thenReturn(3);
        when(channel.isActive()).thenReturn(true);
        final AtomicInteger inFlightCount = new AtomicInteger(0);
        clientConnection.setInFlightMessageCount(inFlightCount);
        clientConnection.setInFlightMessagesSent(true);
        when(pipeline.get(PublishFlowHandler.class)).thenReturn(pubflishFlowHandler);
        publishPollService.pollSharedPublishes("group/topic");
        final ArgumentCaptor<List<PublishWithFuture>> captor = ArgumentCaptor.forClass(List.class);
        verify(publishFlushHandler, times(1)).sendPublishes(captor.capture());
        verify(freePacketIdRanges, times(2)).takeNextId();
        final List<PublishWithFuture> values = captor.getValue();
        assertEquals(2, values.getFirst().getPacketIdentifier());
        assertEquals(QoS.AT_LEAST_ONCE, values.get(0).getQoS());
        assertEquals(1, values.get(0).getSubscriptionIdentifiers().get(0));
        assertEquals(3, values.get(1).getPacketIdentifier());
        assertEquals(QoS.AT_LEAST_ONCE, values.get(1).getQoS());
        assertEquals(1, values.get(1).getSubscriptionIdentifiers().get(0));
        assertEquals(3, inFlightCount.get());
    }

    @Test
    public void test_poll_shared_publishes_messages_in_flight() throws NoMessageIdAvailableException {
        final byte flags = SubscriptionFlag.getDefaultFlags(true, false, false);
        when(sharedSubscriptionService.getSharedSubscriber(anyString()))
                .thenReturn(ImmutableSet.of(new SubscriberWithQoS("client1", 2, flags, 1)));
        when(connectionPersistence.get("client1")).thenReturn(clientConnection);
        when(freePacketIdRanges.takeNextId()).thenReturn(2).thenReturn(3);
        when(channel.isActive()).thenReturn(true);
        clientConnection.setInFlightMessageCount(new AtomicInteger(1));
        clientConnection.setInFlightMessagesSent(true);
        publishPollService.pollSharedPublishes("group/topic");
        verify(clientQueuePersistence, never()).readShared(anyString(), anyInt(), anyLong());
    }

    @Test
    public void test_poll_shared_publishes_messages_qos0_in_flight() throws NoMessageIdAvailableException {
        final PublishFlowHandler pubflishFlowHandler = mock(PublishFlowHandler.class);
        final byte flags = SubscriptionFlag.getDefaultFlags(true, false, false);
        when(sharedSubscriptionService.getSharedSubscriber(anyString()))
                .thenReturn(ImmutableSet.of(new SubscriberWithQoS("client1", 2, flags, 1)));
        when(connectionPersistence.get("client1")).thenReturn(clientConnection);
        when(freePacketIdRanges.takeNextId()).thenReturn(2).thenReturn(3);
        when(channel.isActive()).thenReturn(true);
        when(pipeline.get(PublishFlowHandler.class)).thenReturn(pubflishFlowHandler);
        clientConnection.setInFlightMessageCount(new AtomicInteger(1));
        clientConnection.setInFlightMessagesSent(true);
        publishPollService.pollSharedPublishes("group/topic");
        verify(clientQueuePersistence, never()).readShared(anyString(), anyInt(), anyLong());
    }

    @Test
    public void test_remove_shared_qos0_downgrade() throws NoMessageIdAvailableException {
        final PublishFlowHandler pubflishFlowHandler = mock(PublishFlowHandler.class);
        when(channel.isActive()).thenReturn(true);
        clientConnection.setInFlightMessageCount(new AtomicInteger(0));
        clientConnection.setInFlightMessagesSent(true);
        when(pipeline.get(PublishFlowHandler.class)).thenReturn(pubflishFlowHandler);
        final PUBLISH publish = TestMessageUtil.createMqtt3Publish(QoS.AT_LEAST_ONCE);
        when(clientQueuePersistence.readShared(eq("group/topic"), anyInt(), anyLong()))
                .thenReturn(Futures.immediateFuture(ImmutableList.of(publish)));
        when(freePacketIdRanges.takeNextId()).thenReturn(1);
        publishPollService.pollSharedPublishesForClient("client", "group/topic", 0, false, null, channel);
        // Poll and remove
        verify(clientQueuePersistence).removeShared("group/topic", publish.getUniqueId());
    }

    @Test
    public void test_poll_messages_no_shared_subscriptions_marks_connection_in_single_writer() throws Exception {
        final SingleWriterService.Task<Object> markTask = pollMessagesWithoutSharedSubscriptions();
        // Must not be set outside of the single writer, where it could overwrite the reset of a concurrent SUBSCRIBE.
        assertFalse(clientConnection.getNoSharedSubscription());
        when(clientSessionSubscriptionPersistence.getSharedSubscriptions("client")).thenReturn(ImmutableSet.of());

        markTask.doTask(0);

        assertTrue(clientConnection.getNoSharedSubscription());
        verify(clientSessionSubscriptionPersistence, never()).invalidateSharedSubscriptionCacheAndPoll(anyString(),
                any());
    }

    @Test
    public void test_poll_messages_concurrent_shared_subscribe_does_not_mark_connection() throws Exception {
        final SingleWriterService.Task<Object> markTask = pollMessagesWithoutSharedSubscriptions();
        // The SUBSCRIBE is persisted after the poll has read the subscriptions, but before the connection is marked.
        final Topic topic = new Topic("$share/group/topic", QoS.AT_LEAST_ONCE);
        final Subscription subscription = new Subscription(new Topic("topic", QoS.AT_LEAST_ONCE),
                SubscriptionFlag.getDefaultFlags(true, false, false),
                "group");
        when(clientSessionSubscriptionPersistence.getSharedSubscriptions("client")).thenReturn(ImmutableSet.of(topic));
        when(sharedSubscriptionService.createSubscription(topic)).thenReturn(subscription);

        markTask.doTask(0);

        assertFalse(clientConnection.getNoSharedSubscription());
        // The poll that missed the subscription is repeated and the outdated cache entry is dropped.
        verify(clientSessionSubscriptionPersistence).invalidateSharedSubscriptionCacheAndPoll("client",
                ImmutableSet.of(subscription));
    }

    /**
     * Polls while the client has no shared subscriptions, with a single writer that does not run the submitted task.
     *
     * @return the task that was submitted to the single writer.
     */
    private @NotNull SingleWriterService.Task<Object> pollMessagesWithoutSharedSubscriptions() throws Exception {
        final ProducerQueues subscriptionQueue = mock();
        final SingleWriterService deferredSingleWriter = mock();
        when(deferredSingleWriter.getSubscriptionQueue()).thenReturn(subscriptionQueue);
        when(subscriptionQueue.submit(eq("client"), any())).thenReturn(SettableFuture.create());
        final PublishPollService deferredPollService = new PublishPollServiceImpl(clientQueuePersistence,
                connectionPersistence,
                mock(MessageDroppedService.class),
                sharedSubscriptionService,
                deferredSingleWriter,
                clientSessionSubscriptionPersistence);
        when(freePacketIdRanges.takeNextId()).thenReturn(1);
        when(clientQueuePersistence.readNew(eq("client"), eq(false), any(ImmutableIntArray.class), anyLong()))
                .thenReturn(Futures.immediateFuture(ImmutableList.of()));
        when(sharedSubscriptionService.getSharedSubscriptions(eq("client"), any())).thenReturn(ImmutableSet.of());
        clientConnection.setInFlightMessagesSent(true);

        deferredPollService.pollMessages("client", channel);

        final ArgumentCaptor<SingleWriterService.Task<Object>> taskCaptor = ArgumentCaptor.captor();
        verify(subscriptionQueue).submit(eq("client"), taskCaptor.capture());
        return taskCaptor.getValue();
    }

    private @NotNull PUBLISH createPublish() {
        return TestMessageUtil.createMqtt5Publish(1);
    }
}
