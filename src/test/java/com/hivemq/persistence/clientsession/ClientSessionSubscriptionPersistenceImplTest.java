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
package com.hivemq.persistence.clientsession;

import com.google.common.collect.ImmutableSet;
import com.google.common.util.concurrent.SettableFuture;
import com.hivemq.bootstrap.ClientConnection;
import com.hivemq.bootstrap.ClientConnectionContext;
import com.hivemq.extension.sdk.api.annotations.NotNull;
import com.hivemq.extensions.iteration.Chunker;
import com.hivemq.mqtt.handler.disconnect.MqttServerDisconnector;
import com.hivemq.mqtt.message.QoS;
import com.hivemq.mqtt.message.mqtt5.Mqtt5RetainHandling;
import com.hivemq.mqtt.message.subscribe.Topic;
import com.hivemq.mqtt.services.PublishPollService;
import com.hivemq.mqtt.topic.tree.LocalTopicTree;
import com.hivemq.persistence.ProducerQueues;
import com.hivemq.persistence.SingleWriterService;
import com.hivemq.persistence.clientsession.callback.SubscriptionResult;
import com.hivemq.persistence.connection.ConnectionPersistence;
import com.hivemq.persistence.local.ClientSessionLocalPersistence;
import com.hivemq.persistence.local.ClientSessionSubscriptionLocalPersistence;
import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import util.DummyClientConnection;
import util.TestSingleWriterFactory;

import java.util.concurrent.ExecutionException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyByte;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.anyBoolean;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SuppressWarnings("NullabilityAnnotations")
public class ClientSessionSubscriptionPersistenceImplTest {

    private final @NotNull ClientSessionSubscriptionLocalPersistence localPersistence = mock();
    private final @NotNull LocalTopicTree topicTree = mock();
    private final @NotNull SharedSubscriptionService sharedSubscriptionService = mock();
    private final @NotNull ConnectionPersistence connectionPersistence = mock();
    private final @NotNull ClientSessionLocalPersistence clientSessionLocalPersistence = mock();
    private final @NotNull PublishPollService publishPollService = mock();
    private ClientSessionSubscriptionPersistenceImpl persistence;
    private SingleWriterService singleWriterService;
    @Before
    public void setUp() throws Exception {
        when(topicTree.addTopic(anyString(), any(Topic.class), anyByte(), anyString())).thenReturn(true);
        singleWriterService = TestSingleWriterFactory.defaultSingleWriter();
        persistence = new ClientSessionSubscriptionPersistenceImpl(localPersistence,
                topicTree,
                sharedSubscriptionService,
                singleWriterService,
                connectionPersistence,
                clientSessionLocalPersistence,
                publishPollService,
                new Chunker(),
                mock(MqttServerDisconnector.class));
    }

    @After
    public void tearDown() throws Exception {
        persistence.closeDB();
        singleWriterService.stop();
    }

    @Test(timeout = 60000)
    public void test_add_subscriptions() throws Exception {
        when(clientSessionLocalPersistence.getSession("client")).thenReturn(new ClientSession(true, 360));
        final Topic topic1 = new Topic("topic1", QoS.AT_MOST_ONCE);
        final Topic topic2 = new Topic("topic2", QoS.AT_MOST_ONCE);
        persistence.addSubscriptions("client", ImmutableSet.of(topic1, topic2)).get();
        verify(topicTree, times(2)).addTopic(eq("client"), any(Topic.class), anyByte(), any());
        verify(localPersistence).addSubscriptions(eq("client"), any(ImmutableSet.class), anyLong(), anyInt());
    }

    @Test(timeout = 60000)
    public void test_add_subscriptions_session_expired() throws Exception {
        when(clientSessionLocalPersistence.getSession("client")).thenReturn(null);
        final Topic topic1 = new Topic("topic1", QoS.AT_MOST_ONCE);
        final Topic topic2 = new Topic("topic2", QoS.AT_MOST_ONCE);
        persistence.addSubscriptions("client", ImmutableSet.of(topic1, topic2)).get();
        verify(topicTree, never()).addTopic(anyString(), any(Topic.class), anyByte(), anyString());
        verify(localPersistence, never()).addSubscriptions(eq("client"), any(ImmutableSet.class), anyLong(), anyInt());
    }

    @Test(timeout = 60000)
    public void test_add_subscriptions_shared() throws Exception {
        when(clientSessionLocalPersistence.getSession("client")).thenReturn(new ClientSession(true, 360));
        final Topic topic1 = new Topic("$share/name/topic1", QoS.AT_MOST_ONCE);
        final Topic topic2 = new Topic("$share/name/topic2", QoS.AT_MOST_ONCE);
        persistence.addSubscriptions("client", ImmutableSet.of(topic1, topic2)).get();
        verify(topicTree, times(2)).addTopic(eq("client"), any(Topic.class), anyByte(), anyString());
        verify(localPersistence).addSubscriptions(eq("client"), any(ImmutableSet.class), anyLong(), anyInt());
    }

    @Test
    public void test_add_subscriptions_shared_polls_only_after_subscriptions_are_persisted() throws Exception {
        // A single writer that hands the submitted task to the test instead of running it.
        final ProducerQueues deferredQueue = mock();
        final SingleWriterService deferredSingleWriter = mock();
        when(deferredSingleWriter.getSubscriptionQueue()).thenReturn(deferredQueue);
        when(deferredQueue.submit(eq("client"), any())).thenReturn(SettableFuture.create());
        final ClientSessionSubscriptionPersistenceImpl deferredPersistence =
                new ClientSessionSubscriptionPersistenceImpl(localPersistence,
                        topicTree,
                        sharedSubscriptionService,
                        deferredSingleWriter,
                        connectionPersistence,
                        clientSessionLocalPersistence,
                        publishPollService,
                        new Chunker(),
                        mock(MqttServerDisconnector.class));
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ClientConnection clientConnection = new DummyClientConnection(channel, null);
        clientConnection.setNoSharedSubscription(true);
        when(connectionPersistence.get("client")).thenReturn(clientConnection);
        when(clientSessionLocalPersistence.getSession("client")).thenReturn(new ClientSession(true, 360));
        final ImmutableSet<Topic> topics = ImmutableSet.of(new Topic("$share/name/topic1", QoS.AT_LEAST_ONCE),
                new Topic("$share/name/topic2", QoS.AT_LEAST_ONCE));

        deferredPersistence.addSubscriptions("client", topics);

        final ArgumentCaptor<SingleWriterService.Task<Object>> taskCaptor = ArgumentCaptor.captor();
        verify(deferredQueue).submit(eq("client"), taskCaptor.capture());
        verifyNoInteractions(localPersistence, publishPollService, sharedSubscriptionService);
        assertTrue(clientConnection.getNoSharedSubscription());
        // Also inside the task nothing may happen before the subscriptions are written.
        doAnswer(invocation -> {
            verifyNoInteractions(publishPollService, sharedSubscriptionService);
            assertTrue(clientConnection.getNoSharedSubscription());
            return null;
        }).when(localPersistence).addSubscriptions(eq("client"), eq(topics), anyLong(), eq(0));
        // Publishes that finish during the poll trigger another poll, which must already see the new subscriptions.
        doAnswer(invocation -> {
            assertFalse(clientConnection.getNoSharedSubscription());
            verify(sharedSubscriptionService, atLeastOnce()).invalidateSharedSubscriptionCache("client");
            verify(sharedSubscriptionService).invalidateSharedSubscriberCache(invocation.getArgument(1));
            return null;
        }).when(publishPollService).pollSharedPublishesForClient(any(), any(), anyInt(), anyBoolean(), any(), any());

        taskCaptor.getValue().doTask(0);

        verify(localPersistence).addSubscriptions(eq("client"), eq(topics), anyLong(), eq(0));
        verify(publishPollService, times(2))
                .pollSharedPublishesForClient(eq("client"), anyString(), eq(1), eq(false), any(), eq(channel));
        verify(sharedSubscriptionService, times(2)).invalidateSharedSubscriptionCache("client");
        verify(sharedSubscriptionService).invalidateSharedSubscriberCache("name/topic1");
        verify(sharedSubscriptionService).invalidateSharedSubscriberCache("name/topic2");
        assertFalse(clientConnection.getNoSharedSubscription());
        channel.close();
    }

    @Test
    public void test_invalidate_caches_channel_null() {
        when(connectionPersistence.get("client")).thenReturn(null);
        persistence.invalidateSharedSubscriptionCacheAndPoll("client", ImmutableSet.of());
        verify(publishPollService, never()).pollSharedPublishesForClient(anyString(),
                anyString(),
                anyInt(),
                anyBoolean(),
                anyInt(),
                any(Channel.class));
    }

    @Test
    public void test_invalidate_caches_channel_closed() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.close();
        final ClientConnection clientConnection = new DummyClientConnection(channel, null);
        when(connectionPersistence.get("client")).thenReturn(clientConnection);
        persistence.invalidateSharedSubscriptionCacheAndPoll("client", ImmutableSet.of());
        verify(publishPollService, never()).pollSharedPublishesForClient(anyString(),
                anyString(),
                anyInt(),
                anyBoolean(),
                anyInt(),
                any(Channel.class));
    }

    @Test
    public void test_invalidate_caches_empty_subs() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ClientConnection clientConnection = new DummyClientConnection(channel, null);
        when(connectionPersistence.get("client")).thenReturn(clientConnection);
        persistence.invalidateSharedSubscriptionCacheAndPoll("client", ImmutableSet.of());
        verify(publishPollService, never()).pollSharedPublishesForClient(anyString(),
                anyString(),
                anyInt(),
                anyBoolean(),
                anyInt(),
                any(Channel.class));
        channel.close();
    }

    @Test
    public void test_invalidate_caches_success() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ClientConnection clientConnection = new DummyClientConnection(channel, null);
        channel.attr(ClientConnectionContext.CHANNEL_ATTRIBUTE_NAME).set(clientConnection);
        when(connectionPersistence.get("client")).thenReturn(clientConnection);
        persistence.invalidateSharedSubscriptionCacheAndPoll("client",
                ImmutableSet.of(new Subscription(new Topic("topic", QoS.AT_LEAST_ONCE), (byte) 2, "group")));
        verify(publishPollService).pollSharedPublishesForClient(anyString(),
                anyString(),
                anyInt(),
                anyBoolean(),
                any(),
                any(Channel.class));
        verify(sharedSubscriptionService).invalidateSharedSubscriberCache("group/topic");
        verify(sharedSubscriptionService).invalidateSharedSubscriptionCache("client");
        channel.close();
    }

    @Test(timeout = 60000)
    public void test_remove_subscriptions_responsible() throws ExecutionException, InterruptedException {
        persistence.removeSubscriptions("client", ImmutableSet.of("topic1", "topic2")).get();
        verify(topicTree, times(2)).removeSubscriber(eq("client"), anyString(), any());
    }

    @Test(timeout = 60000)
    public void test_remove_shared_subscriptions() throws ExecutionException, InterruptedException {
        persistence.removeSubscriptions("client", ImmutableSet.of("$share/group/topic1", "$share/group/topic2")).get();
        verify(topicTree, times(2)).removeSubscriber(eq("client"), anyString(), anyString());
        verify(localPersistence).removeSubscriptions(eq("client"),
                eq(ImmutableSet.of("$share/group/topic1", "$share/group/topic2")),
                anyLong(),
                anyInt());
    }

    @Test(timeout = 60000)
    public void test_addSubscription() throws Exception {
        when(clientSessionLocalPersistence.getSession("client")).thenReturn(new ClientSession(true, 350));
        final Topic topic = new Topic("topic/1", QoS.AT_LEAST_ONCE, true, true, Mqtt5RetainHandling.DO_NOT_SEND, 1);
        persistence.addSubscription("client", topic).get();
        verify(topicTree).addTopic(eq("client"), eq(topic), eq((byte) 12), eq(null));
        verify(localPersistence).addSubscription(eq("client"), eq(topic), anyLong(), anyInt());
    }

    @Test(timeout = 60000)
    public void test_getSubscriptions() throws Exception {
        when(clientSessionLocalPersistence.getSession("client")).thenReturn(new ClientSession(true, 350));
        final Topic topic = new Topic("topic/1", QoS.AT_LEAST_ONCE, true, true, Mqtt5RetainHandling.DO_NOT_SEND, 1);
        when(localPersistence.getSubscriptions("client")).thenReturn(ImmutableSet.of(topic));
        final ImmutableSet<Topic> subscriptions = persistence.getSubscriptions("client");
        assertEquals(1, subscriptions.size());
    }

    @Test(timeout = 60000)
    public void test_addSubscription_no_session_found() throws Exception {
        when(clientSessionLocalPersistence.getSession("client")).thenReturn(null);
        final Topic topic = new Topic("topic/1", QoS.AT_LEAST_ONCE, true, true, Mqtt5RetainHandling.DO_NOT_SEND, 1);
        final SubscriptionResult subscriptionResult = persistence.addSubscription("client", topic).get();
        assertNull(subscriptionResult);
        verify(topicTree, never()).addTopic(eq("client"), eq(topic), eq((byte) 12), eq(null));
        verify(localPersistence, never()).addSubscription(eq("client"), eq(topic), anyLong(), anyInt());
    }

    @Test(timeout = 60000)
    public void test_addSubscription_shared() throws Exception {
        when(clientSessionLocalPersistence.getSession("client")).thenReturn(new ClientSession(true, 350));
        final Topic topicShared = new Topic("topic/1", QoS.AT_LEAST_ONCE);
        final Topic topic =
                new Topic("$share/group1/topic/1", QoS.AT_LEAST_ONCE, true, true, Mqtt5RetainHandling.DO_NOT_SEND, 1);
        persistence.addSubscription("client", topic).get();
        verify(topicTree).addTopic(eq("client"), eq(topicShared), eq((byte) 14), eq("group1"));
        verify(localPersistence).addSubscription(eq("client"), eq(topic), anyLong(), anyInt());
    }

    @Test
    public void test_get_shared_subscription() throws ExecutionException, InterruptedException {
        when(localPersistence.getSubscriptions("client"))
                .thenReturn(ImmutableSet.of(new Topic("$share/group/topic", QoS.AT_LEAST_ONCE)));
        final ImmutableSet<Topic> subscriptions = persistence.getSharedSubscriptions("client");
        assertEquals(1, subscriptions.size());
    }

    @Test(timeout = 60000)
    public void test_addSubscription_shared_qos2() throws Exception {
        when(clientSessionLocalPersistence.getSession("client")).thenReturn(new ClientSession(true, 350));
        final Topic expectedTopicTree = new Topic("topic/1", QoS.AT_LEAST_ONCE);
        final Topic expectedLocal = new Topic("$share/group1/topic/1", QoS.AT_LEAST_ONCE);
        final Topic topic =
                new Topic("$share/group1/topic/1", QoS.EXACTLY_ONCE, true, true, Mqtt5RetainHandling.DO_NOT_SEND, 1);
        persistence.addSubscription("client", topic).get();
        verify(topicTree).addTopic(eq("client"), eq(expectedTopicTree), eq((byte) 14), eq("group1"));
        verify(localPersistence).addSubscription(eq("client"), eq(expectedLocal), anyLong(), anyInt());
    }
}
