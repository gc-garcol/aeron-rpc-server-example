package com.example.auction.gateway.http;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

class StaticFileServerTest
{
    private final StaticFileServer server = StaticFileServer.start(0, "web");
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @AfterEach
    void stop()
    {
        server.close();
    }

    @Test
    void servesIndexAtRoot() throws Exception
    {
        final HttpResponse<String> response = get("/");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
            type -> assertThat(type).startsWith("text/html"));
        assertThat(response.body()).contains("<title>Đấu giá trực tuyến</title>");
    }

    @Test
    void servesJavaScriptWithCorrectContentType() throws Exception
    {
        final HttpResponse<String> response = get("/js/app.js");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
            type -> assertThat(type).startsWith("text/javascript"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/%2E%2E/%2E%2E/pom.xml", "/js/%2E%2E/%2E%2E/logback.xml", "/missing.js"})
    void returns404ForTraversalAndMissingFiles(final String path) throws Exception
    {
        assertThat(get(path).statusCode()).isEqualTo(404);
    }

    @Test
    void frontendIsPackagedWithoutTests()
    {
        final ClassLoader loader = StaticFileServerTest.class.getClassLoader();

        assertThat(loader.getResource("web/index.html")).isNotNull();
        assertThat(loader.getResource("web/js/app.js")).isNotNull();
        assertThat(loader.getResource("web/test/auction-state.test.mjs")).isNull();
    }

    private HttpResponse<String> get(final String path) throws Exception
    {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path)).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    }
}
