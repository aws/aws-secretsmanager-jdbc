/*
 * Copyright 2018 Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"). You may not use this file except in compliance with
 * the License. A copy of the License is located at
 *
 * http://aws.amazon.com/apache2.0
 *
 * or in the "license" file accompanying this file. This file is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR
 * CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions
 * and limitations under the License.
 */
package com.amazonaws.secretsmanager.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.sql.DriverManager;
import java.sql.SQLException;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.amazonaws.secretsmanager.caching.SecretCache;
import com.amazonaws.secretsmanager.caching.SecretCacheConfiguration;
import com.amazonaws.secretsmanager.util.Config;
import com.amazonaws.secretsmanager.util.JDBCSecretCacheBuilderProvider;
import com.amazonaws.secretsmanager.util.PropertyException;
import com.amazonaws.secretsmanager.util.TestClass;

import software.amazon.awssdk.core.client.config.SdkAdvancedClientOption;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import uk.org.webcompere.systemstubs.environment.EnvironmentVariables;
import uk.org.webcompere.systemstubs.jupiter.SystemStub;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import uk.org.webcompere.systemstubs.properties.SystemProperties;

@ExtendWith(SystemStubsExtension.class)
class CacheItemTTLTest extends TestClass {
    private static final String PROPERTY = "drivers.cacheItemTTL";
    private static final String ENV = "AWS_SECRET_JDBC_CACHE_ITEM_TTL";

    @SystemStub
    private EnvironmentVariables environment = new EnvironmentVariables();

    @SystemStub
    private SystemProperties properties = new SystemProperties();

    @BeforeEach
    void setUp() {
        environment.set("AWS_SECRET_JDBC_REGION", "us-west-2");
        environment.remove(ENV);
        System.clearProperty(PROPERTY);
    }

    @Test
    void usesCacheLibraryDefaultWhenUnset() throws SQLException {
        assertEquals(SecretCacheConfiguration.DEFAULT_CACHE_ITEM_TTL, defaultDriverTTL());
    }

    @Test
    void readsMillisecondsBeyondIntegerRange() throws SQLException {
        properties.set(PROPERTY, "2592000000");
        assertEquals(2592000000L, defaultDriverTTL());
    }

    @Test
    void environmentOverridesInvalidProperty() throws SQLException {
        properties.set(PROPERTY, "invalid");
        environment.set(ENV, "60000");
        assertEquals(60000L, defaultDriverTTL());
    }

    @Test
    void environmentTakesPrecedenceOverFileUnlessBlank() {
        Config config = Config.loadConfigFrom("cache-ttl/secretsmanager.properties");
        JDBCSecretCacheBuilderProvider provider = new JDBCSecretCacheBuilderProvider(config);
        environment.set(ENV, "  ");
        try (SecretCache cache = provider.buildCache()) {
            assertEquals(120000L, cacheTTL(cache));
        }
        environment.set(ENV, "60000");
        try (SecretCache cache = provider.buildCache()) {
            assertEquals(60000L, cacheTTL(cache));
        }
    }

    @Test
    void rejectsInvalidProperty() {
        for (String value : new String[] {"0", "-1", "abc", "9223372036854775807", "9223372036854775808"}) {
            properties.set(PROPERTY, value);
            PropertyException error = Assertions.assertThrows(PropertyException.class, this::defaultDriverTTL, value);
            assertTrue(error.getMessage().contains(PROPERTY));
        }
    }

    @Test
    void invalidEnvironmentDoesNotSilentlyUseProperty() {
        properties.set(PROPERTY, "60000");
        environment.set(ENV, "invalid");
        PropertyException error = Assertions.assertThrows(PropertyException.class, this::defaultDriverTTL);
        assertTrue(error.getMessage().contains(ENV));
    }

    @Test
    void suppliedCacheConfigurationTakesPrecedence() throws SQLException {
        environment.set(ENV, "invalid");
        SecretCacheConfiguration config = new SecretCacheConfiguration()
                .withClient(mock(SecretsManagerClient.class)).withCacheItemTTL(42000L);
        AWSSecretsManagerDummyDriver driver = new AWSSecretsManagerDummyDriver(config);
        try {
            SecretCache cache = (SecretCache) getFieldFrom(driver, "secretCache");
            assertEquals(42000L, ((SecretCacheConfiguration) getFieldFrom(cache, "config")).getCacheItemTTL());
        } finally {
            DriverManager.deregisterDriver(driver);
        }
    }

    private long defaultDriverTTL() throws SQLException {
        AWSSecretsManagerDummyDriver driver = new AWSSecretsManagerDummyDriver();
        try {
            return cacheTTL((SecretCache) getFieldFrom(driver, "secretCache"));
        } finally {
            DriverManager.deregisterDriver(driver);
        }
    }

    private long cacheTTL(SecretCache cache) {
        SecretCacheConfiguration config = (SecretCacheConfiguration) getFieldFrom(cache, "config");
        try (SecretsManagerClient client = config.getClient()) {
            assertEquals("us-west-2", client.serviceClientConfiguration().region().id());
            assertTrue(client.serviceClientConfiguration().overrideConfiguration()
                    .advancedOption(SdkAdvancedClientOption.USER_AGENT_SUFFIX).orElse("").startsWith("AwsSecretCache/"));
            return config.getCacheItemTTL();
        }
    }
}
