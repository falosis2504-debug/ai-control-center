package dev.acc.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-process SSE fan-out. Messages are invalidation hints ({seq, eventType, ids}); clients refetch what they show.
 * Clients reconnect with Last-Event-ID / ?after=seq and fetch missed events from /api/v1/events, so a dropped
 * connection never loses state. A broker (Redis etc.) is only needed if the control plane is scaled out.
 */
@Component
public class EventBus {
    private static final Logger log = LoggerFactory.getLogger(EventBus.class);
    private final CopyOnWriteArrayList<SseEmitter> emitters = new CopyOnWriteArrayList<>();

    public SseEmitter subscribe() {
        SseEmitter em = new SseEmitter(0L);
        emitters.add(em);
        em.onCompletion(() -> emitters.remove(em));
        em.onTimeout(() -> emitters.remove(em));
        em.onError(t -> emitters.remove(em));
        try {
            em.send(SseEmitter.event().name("hello").data(Map.of("ok", true)).reconnectTime(3000));
        } catch (IOException e) {
            emitters.remove(em);
        }
        return em;
    }

    public void publish(Map<String, Object> msg) {
        for (SseEmitter em : emitters) {
            try {
                em.send(SseEmitter.event().id(String.valueOf(msg.get("seq"))).name("change").data(msg));
            } catch (Exception e) {
                emitters.remove(em);
            }
        }
    }

    /** Keep-alive so proxies don't cut idle streams and clients can detect staleness. */
    @Scheduled(fixedDelay = 15000)
    public void ping() {
        for (SseEmitter em : emitters) {
            try {
                em.send(SseEmitter.event().name("ping").data(Map.of("t", System.currentTimeMillis())));
            } catch (Exception e) {
                emitters.remove(em);
            }
        }
    }

    public int subscribers() { return emitters.size(); }
}
