package com.acme.cmdb.graph;

import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Neo4j driver wiring. Creating the driver does not open a connection, so the
 * application still starts when the graph store is down; query paths then return
 * {@code degraded=true} (M1 review focus 5).
 */
@Configuration
public class GraphConfiguration {

    @Bean(destroyMethod = "close")
    public Driver neo4jDriver(
            @Value("${cmdb.graph.uri:bolt://localhost:7687}") String uri,
            @Value("${cmdb.graph.username:neo4j}") String username,
            @Value("${cmdb.graph.password:neo4j}") String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return GraphDatabase.driver(uri, AuthTokens.none());
        }
        return GraphDatabase.driver(uri, AuthTokens.basic(username, password));
    }
}