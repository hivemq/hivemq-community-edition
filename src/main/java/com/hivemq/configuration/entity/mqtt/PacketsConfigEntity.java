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
package com.hivemq.configuration.entity.mqtt;

import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlRootElement;

import static com.hivemq.configuration.entity.mqtt.MqttConfigurationDefaults.MAX_PACKET_SIZE_DEFAULT;

/**
 * @author Florian Limpöck
 * @since  4.0.0
 */
@XmlRootElement(name = "packets")
@XmlAccessorType(XmlAccessType.NONE)
@SuppressWarnings({"FieldMayBeFinal", "FieldCanBeLocal"})
public class PacketsConfigEntity {

    @XmlElement(name = "max-packet-size", defaultValue = "10485760")
    private int maxPacketSize = MAX_PACKET_SIZE_DEFAULT;
    public int getMaxPacketSize() {
        return maxPacketSize;
    }
}
