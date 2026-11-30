package cloud.cholewa.aircon.automation;

import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

//The clients of presence-service and energy-service (HAS-385): what each reads, and that no list, no grid or an error
//is a failed call - never an empty house nor a grid present
class AutomationClientsTest {

    private MockWebServer server;
    private PresenceClient presence;
    private EnergyClient energy;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        final WebClient client = WebClient.builder().baseUrl("http://localhost:" + server.getPort()).build();
        presence = new PresenceClient(client);
        energy = new EnergyClient(client);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void should_read_where_the_members_are() throws InterruptedException {
        server.enqueue(json("""
            [{"name":"Krzysztof","present":false,"since":"2026-11-07T18:45:00","lastCheckedAt":"2026-11-07T19:59:00"}]
            """));

        presence.residents().as(StepVerifier::create)
            .expectNext(List.of(new ResidentPresence("Krzysztof", false, LocalDateTime.of(2026, 11, 7, 18, 45),
                LocalDateTime.of(2026, 11, 7, 19, 59))))
            .verifyComplete();
        assertThat(server.takeRequest().getUrl().encodedPath()).isEqualTo("/home/presence/residents/presence");
    }

    @Test
    void should_fail_on_presence_service_without_a_list_or_in_error() {
        server.enqueue(new MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").build());
        server.enqueue(new MockResponse.Builder().code(503).build());

        presence.residents().as(StepVerifier::create).expectError().verify();
        presence.residents().as(StepVerifier::create).expectError().verify();
    }

    @Test
    void should_read_the_grid_and_the_load_shedding_and_nothing_else() throws InterruptedException {
        server.enqueue(json("""
            {"sources":[{"source":"meter","reachable":true}],"grid":{"state":"lost","since":"2026-11-07T19:58:00"},
             "inverter":{"workMode":"self use"},"shedding":{"active":true,"since":"2026-11-07T19:58:30"}}
            """));

        energy.status().as(StepVerifier::create)
            .expectNext(new EnergyClient.EnergyStatus(new GridState("lost", LocalDateTime.of(2026, 11, 7, 19, 58)),
                new LoadShedding(true, LocalDateTime.of(2026, 11, 7, 19, 58, 30))))
            .verifyComplete();
        assertThat(server.takeRequest().getUrl().encodedPath()).isEqualTo("/home/energy/status");
    }

    //energy-service writes a grid not known as a null state: not known, never present
    @Test
    void should_read_a_grid_not_known() {
        server.enqueue(json("{\"grid\":{\"state\":null}}"));

        energy.status().as(StepVerifier::create)
            .assertNext(status -> {
                assertThat(status.grid().lost()).isFalse();
                assertThat(status.grid().present()).isFalse();
            })
            .verifyComplete();
    }

    //HAS-526: an energy-service that does not answer the load shedding yet (after a start, or older than 0.25.0) - not
    //known, never off; one over - off, with its endsAt left unread
    @Test
    void should_read_a_load_shedding_not_known_and_one_off() {
        server.enqueue(json("""
            {"grid":{"state":"present","since":"2026-11-07T19:58:00"}}
            """));
        server.enqueue(json("""
            {"grid":{"state":"present","since":"2026-11-07T19:58:00"},"shedding":{"active":false}}
            """));

        energy.status().as(StepVerifier::create)
            .assertNext(status -> {
                assertThat(status.shedding()).isEqualTo(LoadShedding.unknown());
                assertThat(status.shedding().on()).isFalse();
            })
            .verifyComplete();
        energy.status().as(StepVerifier::create)
            .assertNext(status -> assertThat(status.shedding()).isEqualTo(new LoadShedding(false, null)))
            .verifyComplete();
    }

    @Test
    void should_fail_on_energy_service_without_the_grid_or_in_error() {
        server.enqueue(json("{\"sources\":[]}"));
        server.enqueue(new MockResponse.Builder().code(500).build());

        energy.status().as(StepVerifier::create).expectError().verify();
        energy.status().as(StepVerifier::create).expectError().verify();
    }

    private static MockResponse json(final String body) {
        return new MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build();
    }
}
