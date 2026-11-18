package com.ticketing.service;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Keeps track of browser SSE connections: public seat streams and organiser dashboard streams. */
@Component
public class SseHub {
    public enum Kind { SEATS, DASHBOARD }

    private final Map<String, Set<SseEmitter>> emitters = new ConcurrentHashMap<>();

    private static String key(Kind k, UUID eventId) {
        return k + ":" + eventId;
    }

    public SseEmitter subscribe(Kind kind, UUID eventId) {
        SseEmitter em = new SseEmitter(30 * 60 * 1000L);
        String k = key(kind, eventId);
        emitters.computeIfAbsent(k, x -> new CopyOnWriteArraySet<>()).add(em);
        Runnable remove = () -> {
            Set<SseEmitter> s = emitters.get(k);
            if (s != null) s.remove(em);
        };
        em.onCompletion(remove);
        em.onTimeout(remove);
        em.onError(e -> remove.run());
        try {
            em.send(SseEmitter.event().name("hello").data("ok"));
        } catch (IOException e) {
            remove.run();
        }
        return em;
    }

    public void broadcast(Kind kind, UUID eventId, String name, Object data) {
        Set<SseEmitter> set = emitters.get(key(kind, eventId));
        if (set == null) return;
        for (SseEmitter em : set) {
            try {
                em.send(SseEmitter.event().name(name).data(data));
            } catch (Exception e) {
                set.remove(em);
            }
        }
    }

    @Scheduled(fixedRate = 20000)
    void heartbeat() {
        emitters.values().forEach(set -> {
            for (SseEmitter em : set) {
                try {
                    em.send(SseEmitter.event().comment("ping"));
                } catch (Exception e) {
                    set.remove(em);
                }
            }
        });
    }
}
