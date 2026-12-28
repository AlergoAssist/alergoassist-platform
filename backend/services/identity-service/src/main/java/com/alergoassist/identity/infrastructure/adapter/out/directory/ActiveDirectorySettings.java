package com.alergoassist.identity.infrastructure.adapter.out.directory;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("identity.active-directory")
record ActiveDirectorySettings(String url, String baseDn, String userSearchBase, String servicePrincipal,
                               String servicePassword, String servicePasswordFile, String trustStorePath,
                               String trustStorePassword, String trustStorePasswordFile, String trustStoreType,
                               int connectTimeoutMs, int readTimeoutMs) {
    @Override
    public String toString() {
        return "ActiveDirectorySettings";
    }
}
