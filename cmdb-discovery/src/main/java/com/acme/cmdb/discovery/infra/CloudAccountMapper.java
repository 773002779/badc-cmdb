package com.acme.cmdb.discovery.infra;

import com.acme.cmdb.discovery.domain.CloudAccount;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Repository for {@code cloud_account}. */
@Repository
public class CloudAccountMapper {

    private static final String COLUMNS =
            "id, provider, account_id, alias, credential_cipher, credential_key_id, regions, "
                    + "status, last_check_at, last_check_result, created_at";

    private static final RowMapper<CloudAccount> ROW_MAPPER = (rs, rowNum) -> new CloudAccount(
            rs.getLong("id"),
            rs.getString("provider"),
            rs.getString("account_id"),
            rs.getString("alias"),
            rs.getString("credential_cipher"),
            rs.getString("credential_key_id"),
            DiscoveryJson.readStringList(rs.getString("regions")),
            rs.getString("status"),
            DiscoveryJson.instant(rs, "last_check_at"),
            DiscoveryJson.readMap(rs.getString("last_check_result")),
            DiscoveryJson.instant(rs, "created_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public CloudAccountMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long insert(CloudAccount account) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("provider", account.provider())
                .addValue("accountId", account.accountId())
                .addValue("alias", account.alias())
                .addValue("credentialCipher", account.credentialCipher())
                .addValue("credentialKeyId", account.credentialKeyId())
                .addValue("regions", DiscoveryJson.write(account.regions()))
                .addValue("status", account.status());
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO cloud_account (provider, account_id, alias, credential_cipher,
                                           credential_key_id, regions, status)
                VALUES (:provider, :accountId, :alias, :credentialCipher, :credentialKeyId,
                        CAST(:regions AS jsonb), :status)
                """, params, keyHolder, new String[]{"id"});
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("cloud_account insert did not return an id");
        }
        return key.longValue();
    }

    public Optional<CloudAccount> findById(long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM cloud_account WHERE id = :id",
                Map.of("id", id), ROW_MAPPER).stream().findFirst();
    }

    public List<CloudAccount> findActive() {
        return jdbc.query("SELECT " + COLUMNS + " FROM cloud_account WHERE status = 'active' "
                + "ORDER BY id", Map.of(), ROW_MAPPER);
    }

    public List<CloudAccount> findAll() {
        return jdbc.query("SELECT " + COLUMNS + " FROM cloud_account ORDER BY id", ROW_MAPPER);
    }

    public void update(long id, String alias, String credentialCipher, String credentialKeyId,
                       List<String> regions, String status) {
        jdbc.update("""
                UPDATE cloud_account
                   SET alias = :alias,
                       credential_cipher = :credentialCipher,
                       credential_key_id = :credentialKeyId,
                       regions = CAST(:regions AS jsonb),
                       status = :status
                 WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("alias", alias)
                .addValue("credentialCipher", credentialCipher)
                .addValue("credentialKeyId", credentialKeyId)
                .addValue("regions", DiscoveryJson.write(regions))
                .addValue("status", status));
    }

    public void updateCheck(long id, Instant checkedAt, Map<String, Object> result) {
        jdbc.update("""
                UPDATE cloud_account
                   SET last_check_at = :checkedAt,
                       last_check_result = CAST(:result AS jsonb)
                 WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("checkedAt", DiscoveryJson.timestamp(checkedAt))
                .addValue("result", DiscoveryJson.write(result)));
    }

    public void delete(long id) {
        jdbc.update("DELETE FROM cloud_account WHERE id = :id", Map.of("id", id));
    }
}