package com.acme.cmdb.discovery.app;

import com.acme.cmdb.discovery.domain.CloudAccount;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Decrypts one account's credential envelope for a collection run.
 *
 * <p>The plaintext map exists only in memory for the duration of the connector
 * call. Connectors must never log it or include it in error messages.</p>
 */
@Component
public class CloudCredentialReader {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, String>> CREDENTIALS = new TypeReference<>() {
    };

    private final CredentialCipher cipher;

    public CloudCredentialReader(CredentialCipher cipher) {
        this.cipher = cipher;
    }

    public Map<String, String> read(CloudAccount account) {
        try {
            return new LinkedHashMap<>(JSON.readValue(
                    cipher.decrypt(account.credentialCipher()), CREDENTIALS));
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Cannot decrypt credentials of account " + account.id(), e);
        }
    }
}