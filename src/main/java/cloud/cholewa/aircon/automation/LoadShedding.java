package cloud.cholewa.aircon.automation;

import java.time.LocalDateTime;

//The load shedding as energy-service says it (HAS-526, SheddingReply of GET /home/energy/status, energy-service >=
//0.25.0): active - true while the house sheds its loads during an outage of the grid, null while not known (energy-service
//leaves the whole object out until it read it after a start, and an older energy-service has none) - never read as off
//nor as on; since - when it started, the episode of the commands it sends
public record LoadShedding(Boolean active, LocalDateTime since) {

    public static LoadShedding unknown() {
        return new LoadShedding(null, null);
    }

    public boolean on() {
        return Boolean.TRUE.equals(active);
    }
}
