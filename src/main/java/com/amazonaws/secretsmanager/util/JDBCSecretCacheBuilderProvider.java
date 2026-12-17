package com.amazonaws.secretsmanager.util;

import java.net.URI;

import com.amazonaws.secretsmanager.caching.SecretCache;
import com.amazonaws.secretsmanager.caching.SecretCacheConfiguration;
import com.amazonaws.secretsmanager.caching.cache.internal.VersionInfo;
import com.amazonaws.secretsmanager.sql.AWSSecretsManagerDriver;

import software.amazon.awssdk.core.client.config.SdkAdvancedClientOption;
import software.amazon.awssdk.http.crt.AwsCrtHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClientBuilder;
import software.amazon.awssdk.utils.StringUtils;

/**
 * <p>
 *  A class for providing JDBC driver the secrets cache builder.
 *
 * Checks the config file and environment variables for overrides to the default
 * region and applies those changes to the provided secret cache builder.
 * Supports Post-Quantum TLS (PQTLS) configuration via AwsCrtHttpClient. 
 * </p>
 */
public class JDBCSecretCacheBuilderProvider {

    /**
     * Configuration property to override PrivateLink DNS URL for Secrets Manager
     */
    static final String PROPERTY_VPC_ENDPOINT_URL = "vpcEndpointUrl";

    static final String PROPERTY_VPC_ENDPOINT_REGION = "vpcEndpointRegion";

    /**
     * Configuration properties to override the default region
     */
    static final String PROPERTY_REGION = "region";

    /**
     * Configuration property to enable Post-Quantum TLS
     */
    static final String PROPERTY_POST_QUANTUM_TLS_ENABLED = "postQuantumTlsEnabled";

    static final String REGION_ENVIRONMENT_VARIABLE = "AWS_SECRET_JDBC_REGION";

    private static final String CACHE_ITEM_TTL_PROPERTY = AWSSecretsManagerDriver.PROPERTY_PREFIX + ".cacheItemTTL";
    private static final String CACHE_ITEM_TTL_ENVIRONMENT_VARIABLE = "AWS_SECRET_JDBC_CACHE_ITEM_TTL";

    private Config configFile;

    /**
     * Constructs the provider with the default configuration.
     */
    public JDBCSecretCacheBuilderProvider() {
        this(Config.loadMainConfig());
    }

    /**
     * Constructs the provider with the provided configuration.
     * @param config Config to use for provider
     */
    public JDBCSecretCacheBuilderProvider(Config config) {
        configFile = config;
    }

    /**
     * Builds the driver's cache, giving a non-blank environment override precedence over the property.
     *
     * @return the configured cache
     * @throws PropertyException if the cache item TTL is invalid
     */
    public SecretCache buildCache() {
        String source = CACHE_ITEM_TTL_ENVIRONMENT_VARIABLE;
        String value = System.getenv(source);
        if (StringUtils.isBlank(value)) {
            source = CACHE_ITEM_TTL_PROPERTY;
            value = configFile.getStringPropertyWithDefault(source, null);
        }
        if (value == null) {
            return new SecretCache(build());
        }

        long ttl;
        try {
            ttl = Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw new PropertyException(source + " must be a whole number of milliseconds.", e);
        }
        // The cache adds the refresh interval to the current time in milliseconds.
        if (ttl <= 0 || ttl > Long.MAX_VALUE - System.currentTimeMillis()) {
            throw new PropertyException(source + " must be positive and fit in a refresh timestamp.");
        }

        // SecretCache only adds its user agent automatically when given a client builder.
        SecretsManagerClient client = build().overrideConfiguration(override ->
                override.putAdvancedOption(SdkAdvancedClientOption.USER_AGENT_SUFFIX, VersionInfo.USER_AGENT)).build();
        return new SecretCache(new SecretCacheConfiguration().withCacheItemTTL(ttl).withClient(client));
    }

    /**
     * Provides the secrets cache builder.
     *
     * 1) If Post-Quantum TLS is enabled, configures AwsCrtHttpClient with PQTLS support
     * 2) If a PrivateLink DNS endpoint URL and region are given in the Config, then they are used to configure the endpoint.
     * 3) The AWS_SECRET_JDBC_REGION environment variable is checked. If set, it is used to configure the region.
     * 4) The region variable file is checked in the provided Config and, if set, used to configure the region.
     * 5) Finally, if none of these are not found, the default region provider chain is used.
     *
     * @return the built secret cache.
     */
    public SecretsManagerClientBuilder build() {

        SecretsManagerClientBuilder builder = SecretsManagerClient.builder();

        //Retrieve data from information sources.
        String vpcEndpointUrl = configFile.getStringPropertyWithDefault(AWSSecretsManagerDriver.PROPERTY_PREFIX+"."+PROPERTY_VPC_ENDPOINT_URL, null);
        String vpcEndpointRegion = configFile.getStringPropertyWithDefault(AWSSecretsManagerDriver.PROPERTY_PREFIX+"."+PROPERTY_VPC_ENDPOINT_REGION, null);
        String envRegion = System.getenv(REGION_ENVIRONMENT_VARIABLE);
        String configRegion = configFile.getStringPropertyWithDefault(AWSSecretsManagerDriver.PROPERTY_PREFIX+"."+PROPERTY_REGION, null);
        boolean postQuantumTlsEnabled = configFile.getBooleanPropertyWithDefault(AWSSecretsManagerDriver.PROPERTY_PREFIX+"."+PROPERTY_POST_QUANTUM_TLS_ENABLED, false);

        // Configure Post-Quantum TLS if enabled
        if (postQuantumTlsEnabled) {
            builder.httpClientBuilder(AwsCrtHttpClient.builder().postQuantumTlsEnabled(true));
        }

        // Apply settings to our builder configuration.
        if (StringUtils.isNotBlank(vpcEndpointUrl) && StringUtils.isNotBlank(vpcEndpointRegion)) {
            builder.endpointOverride(URI.create(vpcEndpointUrl)).region(Region.of(vpcEndpointRegion));
        } else if (StringUtils.isNotBlank(envRegion)) {
            builder.region(Region.of(envRegion));
        } else if (StringUtils.isNotBlank(configRegion)) {
            builder.region(Region.of(configRegion));
        }

        return builder;
    }
}
