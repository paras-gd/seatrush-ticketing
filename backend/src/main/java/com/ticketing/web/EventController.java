package com.ticketing.web;

import com.ticketing.config.security.UserPrincipal;
import com.ticketing.service.EventService;
import com.ticketing.service.SeatMapService;
import com.ticketing.service.SseHub;
import com.ticketing.service.WaitingRoomService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/events")
public class EventController {
    private final EventService events;
    private final SeatMapService seatMap;
    private final SseHub sse;
    private final WaitingRoomService waitingRoom;

    public EventController(EventService events, SeatMapService seatMap, SseHub sse, WaitingRoomService waitingRoom) {
        this.events = events;
        this.seatMap = seatMap;
        this.sse = sse;
        this.waitingRoom = waitingRoom;
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        return events.listAll();
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id) {
        return events.get(id);
    }

    @GetMapping("/{id}/seats")
    public List<Map<String, Object>> seats(@PathVariable UUID id) {
        return seatMap.get(id);
    }

    /** Public live feed of seat status changes (Server-Sent Events). */
    @GetMapping("/{id}/stream")
    public SseEmitter stream(@PathVariable UUID id) {
        return sse.subscribe(SseHub.Kind.SEATS, id);
    }

    @PostMapping("/{id}/waiting-room/join")
    public Map<String, Object> join(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal me) {
        if (!Boolean.TRUE.equals(events.requireOnSale(id).get("waiting_room"))) return Map.of("state", "NOT_REQUIRED");
        return waitingRoom.join(id, me.id());
    }

    /** Frees the admission slot (and any queue spot) so the next user can be let in. */
    @PostMapping("/{id}/waiting-room/leave")
    public Map<String, Object> leave(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal me) {
        waitingRoom.leave(id, me.id());
        return Map.of("left", true);
    }

    @GetMapping("/{id}/waiting-room/status")
    public Map<String, Object> status(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal me) {
        return waitingRoom.status(id, me.id());
    }
}
