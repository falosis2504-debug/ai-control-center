package dev.acc.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.Set;

/**
 * In-process SSE fan-out. Messages are invalidation hints ({seq, eventType, ids}); clients refetch what they show.
 * Clients reconnect with Last-Event-ID / ?after=seq and fetch missed events from /api/v1/events, so a dropped
 * connection never loses state. A broker (Redis etc.) is only needed if the control plane is scaled out.
 */
@Component
public class EventBus {
    private static final Logger log = LoggerFactory.getLogger(EventBus.class);
    /** A subscriber and its project visibility (null = all). Fan-out never crosses project scope. */
    record Sub(SseEmitter em, Set<String> projects) {
        boolean sees(Object projectId) { return projects == null || (projectId != null && projects.contains(projectId)); }
    }

    private final CopyOnWriteArrayList<Sub> subs = new CopyOnWriteArrayList<>();

    public SseEmitter subscribe(Set<String> projects) {
        SseEmitter em = new SseEmitter(0L);
        Sub sub = new Sub(em, projects);
        subs.add(sub);
        Runnable remove = () -> subs.remove(sub);
        em.onCompletion(remove);
        em.onTimeout(remove);
        em.onError(t -> remove.run());
        try {
            em.send(SseEmitter.event().name("hello").data(Map.of("ok", true)).reconnectTime(3000));
        } catch (IOException e) {
            remove.run();
        }
        return em;
    }

    public void publish(Map<String, Object> msg) {
        for (Sub s : subs) {
            if (!s.sees(msg.get("projectId"))) continue;
            try {
                s.em().send(SseEmitter.event().id(String.valueOf(msg.get("seq"))).name("change").data(msg));
            } catch (Exception e) {
                subs.remove(s);
            }
        }
    }

    /** For tests: which subscribers would receive a message for this project. */
    int recipients(Object projectId) { return (int) subs.stream().filter(s -> s.sees(projectId)).count(); }

    /** Keep-alive so proxies don't cut idle streams and clients can detect staleness. */
    @Scheduled(fixedDelay = 15000)
    public void ping() {
        for (Sub s : subs) {
            try {
                s.em().send(SseEmitter.event().name("ping").data(Map.of("t", System.currentTimeMillis())));
            } catch (Exception e) {
                subs.remove(s);
            }
        }
    }

    public int subscribers() { return subs.size(); }
}
