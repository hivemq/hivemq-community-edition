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
package com.hivemq.persistence.ioc.provider.local;

import com.hivemq.configuration.service.PersistenceConfigurationService;
import com.hivemq.persistence.local.IncomingMessageFlowInMemoryLocalPersistence;
import com.hivemq.persistence.local.xodus.IncomingMessageFlowXodusLocalPersistence;
import org.junit.Before;
import org.junit.Test;

import javax.inject.Provider;

import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class IncomingMessageFlowPersistenceLocalProviderTest {

    private Provider<IncomingMessageFlowInMemoryLocalPersistence> memoryProvider;
    private Provider<IncomingMessageFlowXodusLocalPersistence> fileProvider;
    private PersistenceConfigurationService persistenceConfigurationService;
    private IncomingMessageFlowInMemoryLocalPersistence memoryPersistence;
    private IncomingMessageFlowXodusLocalPersistence filePersistence;
    private IncomingMessageFlowPersistenceLocalProvider provider;

    @SuppressWarnings("unchecked")
    @Before
    public void setUp() throws Exception {
        memoryProvider = mock(Provider.class);
        fileProvider = mock(Provider.class);
        persistenceConfigurationService = mock(PersistenceConfigurationService.class);
        memoryPersistence = mock(IncomingMessageFlowInMemoryLocalPersistence.class);
        filePersistence = mock(IncomingMessageFlowXodusLocalPersistence.class);
        when(memoryProvider.get()).thenReturn(memoryPersistence);
        when(fileProvider.get()).thenReturn(filePersistence);
        provider = new IncomingMessageFlowPersistenceLocalProvider(memoryProvider,
                fileProvider,
                persistenceConfigurationService);
    }

    @Test
    public void test_file_mode_uses_file_persistence() {
        when(persistenceConfigurationService.getMode())
                .thenReturn(PersistenceConfigurationService.PersistenceMode.FILE);
        assertSame(filePersistence, provider.get());
    }

    @Test
    public void test_memory_mode_uses_memory_persistence() {
        when(persistenceConfigurationService.getMode())
                .thenReturn(PersistenceConfigurationService.PersistenceMode.IN_MEMORY);
        assertSame(memoryPersistence, provider.get());
    }
}
