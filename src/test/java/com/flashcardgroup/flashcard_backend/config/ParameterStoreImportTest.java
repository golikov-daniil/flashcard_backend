package com.flashcardgroup.flashcard_backend.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class ParameterStoreImportTest {

    @Test
    void loadsASsmParameterThroughSpringConfigImport() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().transferTo(OutputStream.nullOutputStream());
            byte[] response = """
                    {"Parameters":[{"Name":"/flashcards/test/imported","Type":"String","Value":"test-value"}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/x-amz-json-1.1");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(response);
            }
        });
        server.start();

        try (var context = new SpringApplicationBuilder(TestConfig.class)
                .web(WebApplicationType.NONE)
                .run("--spring.config.location=optional:classpath:/parameter-store-test.properties",
                        "--spring.config.import=aws-parameterstore:/flashcards/test/",
                        "--spring.cloud.aws.region.static=us-east-1",
                        "--spring.cloud.aws.credentials.access-key=test",
                        "--spring.cloud.aws.credentials.secret-key=test",
                        "--spring.cloud.aws.parameterstore.endpoint=http://127.0.0.1:" + server.getAddress().getPort())) {
            assertThat(context.getEnvironment().getProperty("imported")).isEqualTo("test-value");
        } finally {
            server.stop(0);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TestConfig {
    }
}
