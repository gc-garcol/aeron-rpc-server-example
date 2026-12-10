package com.example.auction.gateway.mqtt;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * EMQX broker for tests. Image tag comes from the {@code emqx.image} system property set by Failsafe,
 * the same tag docker-compose uses.
 */
public final class EmqxContainer extends GenericContainer<EmqxContainer>
{
    public static final int MQTT_PORT = 1883;
    public static final int WS_PORT = 8083;
    public static final int DASHBOARD_PORT = 18083;

    public EmqxContainer()
    {
        super(DockerImageName.parse(System.getProperty("emqx.image", "emqx/emqx:5.10.6")));
        withExposedPorts(MQTT_PORT, WS_PORT, DASHBOARD_PORT);
        waitingFor(Wait.forHttp("/status").forPort(DASHBOARD_PORT).forStatusCode(200)
            .withStartupTimeout(Duration.ofMinutes(2)));
    }

    public String mqttUrl()
    {
        return "tcp://" + getHost() + ":" + getMappedPort(MQTT_PORT);
    }

    /**
     * Forcibly disconnects a client through the EMQX REST API (login with the default dashboard user).
     */
    public void kickClient(final String clientId) throws Exception
    {
        final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        final String base = "http://" + getHost() + ":" + getMappedPort(DASHBOARD_PORT) + "/api/v5";
        final HttpResponse<String> login = http.send(HttpRequest.newBuilder(URI.create(base + "/login"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"admin\",\"password\":\"public\"}"))
            .build(), HttpResponse.BodyHandlers.ofString());
        final Matcher token = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"").matcher(login.body());
        if (login.statusCode() != 200 || !token.find())
        {
            throw new IllegalStateException("EMQX login failed: " + login.statusCode() + " " + login.body());
        }
        final HttpResponse<String> kick = http.send(HttpRequest.newBuilder(URI.create(base + "/clients/" + clientId))
            .header("Authorization", "Bearer " + token.group(1))
            .DELETE()
            .build(), HttpResponse.BodyHandlers.ofString());
        if (kick.statusCode() != 204)
        {
            throw new IllegalStateException("EMQX kick failed: " + kick.statusCode() + " " + kick.body());
        }
    }
}
