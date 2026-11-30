package cloud.cholewa.aircon.automation;

import cloud.cholewa.commons.error.DownstreamErrors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.Optional;

//The grid of the house and its load shedding, from energy-service over k8s DNS (GET /home/energy/status - the grid since
//HAS-385, energy-service >= 0.4.0; the load shedding since HAS-526, energy-service >= 0.25.0), the sources left unread.
//What a failing energy-service says goes to the log; no body, or a body without the grid, is a failed call - never a grid
//present; a body without the load shedding is the load shedding not known, never off
@Slf4j
@Component
public class EnergyClient {

    private final WebClient energyServiceWebClient;

    public EnergyClient(@Qualifier("energyServiceWebClient") final WebClient energyServiceWebClient) {
        this.energyServiceWebClient = energyServiceWebClient;
    }

    public Mono<EnergyStatus> status() {
        return energyServiceWebClient
            .get()
            .uri("/home/energy/status")
            .retrieve()
            .onStatus(HttpStatusCode::isError, response -> DownstreamErrors.read(response)
                .map(error -> {
                    log.warn("energy-service answered {} to the read of the status: {}", error.status().value(),
                        error.errors());
                    return new IllegalStateException("energy-service answered " + error.status().value());
                }))
            .bodyToMono(EnergyStatus.class)
            .filter(status -> status.grid() != null)
            .map(status -> new EnergyStatus(status.grid(),
                Optional.ofNullable(status.shedding()).orElseGet(LoadShedding::unknown)))
            .switchIfEmpty(Mono.error(() -> new IllegalStateException("energy-service answered without the grid")));
    }

    //the answer of GET /home/energy/status, only what this service reads of it
    public record EnergyStatus(GridState grid, LoadShedding shedding) {

        static EnergyStatus unknown() {
            return new EnergyStatus(GridState.unknown(), LoadShedding.unknown());
        }
    }
}
