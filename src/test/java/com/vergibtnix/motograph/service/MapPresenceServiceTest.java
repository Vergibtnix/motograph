package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.MapPresenceSettings;
import com.vergibtnix.motograph.model.MapPresenceSettings.Visibility;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.MapPresenceSettingsRepository;
import com.vergibtnix.motograph.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MapPresenceServiceTest {

    private final MapPresenceSettingsRepository settings = mock(MapPresenceSettingsRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final CurrentUserService current = mock(CurrentUserService.class);
    private final MapPresenceService service = new MapPresenceService(settings, users, current);
    private final Map<Long, MapPresenceSettings> stored = new HashMap<>();
    private final Map<Long, User> all = new HashMap<>();

    @BeforeEach
    void setUp() {
        for (long id = 1; id <= 4; id++) {
            User u = new User("fahrer" + id, "f" + id + "@example.com", null);
            ReflectionTestUtils.setField(u, "id", id);
            all.put(id, u);
        }
        when(settings.findById(any())).thenAnswer(inv -> Optional.ofNullable(stored.get((Long) inv.getArgument(0))));
        when(settings.save(any())).thenAnswer(inv -> {
            MapPresenceSettings s = inv.getArgument(0);
            stored.put(s.getUserId(), s);
            return s;
        });
        when(users.findAllById(any())).thenAnswer(inv -> {
            List<User> found = new ArrayList<>();
            for (Object id : (Iterable<?>) inv.getArgument(0)) if (all.containsKey(id)) found.add(all.get(id));
            return found;
        });
        when(users.findAll()).thenAnswer(inv -> new ArrayList<>(all.values()));
    }

    private void as(long id) {
        when(current.getCurrentUser()).thenReturn(all.get(id));
    }

    private void share(long id, Visibility visibility, Long... allowed) {
        as(id);
        service.save(new MapPresenceService.SettingsRequest(true, visibility, List.of(allowed)));
        service.report(new MapPresenceService.PositionRequest(47.0 + id / 100.0, 11.0, null, 50.0, 5.0));
    }

    private List<Long> visibleIds(long viewer) {
        as(viewer);
        return service.visible().riders().stream().map(MapPresenceService.RiderOnMap::userId).toList();
    }

    @Test
    void notDecidedBeforeFirstAnswer() {
        as(1);
        assertThat(service.settings().decided()).isFalse();
        service.save(new MapPresenceService.SettingsRequest(false, null, null));
        assertThat(service.settings().decided()).isTrue();
        assertThat(service.settings().sharing()).isFalse();
    }

    @Test
    void visibilityAllAndSelected() {
        share(1, Visibility.ALL);
        share(2, Visibility.SELECTED, 3L);
        share(3, Visibility.ALL);

        assertThat(visibleIds(1)).containsExactly(3L);          // 2 hat nur 3 freigegeben
        assertThat(visibleIds(3)).containsExactly(1L, 2L);
        assertThat(visibleIds(2)).containsExactly(1L, 3L);
    }

    @Test
    void invisibleRiderSeesNobodyAndIsNotSeen() {
        share(1, Visibility.ALL);
        as(4);
        service.save(new MapPresenceService.SettingsRequest(false, Visibility.ALL, null));
        // Position wird verworfen
        assertThat(service.report(new MapPresenceService.PositionRequest(47.0, 11.0, null, null, null))).isFalse();

        as(4);
        MapPresenceService.MapView view = service.visible();
        assertThat(view.sharing()).isFalse();
        assertThat(view.riders()).isEmpty();
        assertThat(visibleIds(1)).isEmpty();
    }

    @Test
    void switchingOffRemovesPositionImmediately() {
        share(1, Visibility.ALL);
        share(2, Visibility.ALL);
        assertThat(visibleIds(2)).containsExactly(1L);

        as(1);
        service.save(new MapPresenceService.SettingsRequest(false, Visibility.ALL, null));
        assertThat(visibleIds(2)).isEmpty();
    }

    @Test
    void selectedNeedsAtLeastOnePersonAndIgnoresSelfAndUnknown() {
        as(1);
        assertThatThrownBy(() -> service.save(new MapPresenceService.SettingsRequest(true, Visibility.SELECTED, List.of(1L, 99L))))
                .isInstanceOf(ResponseStatusException.class);
        MapPresenceService.SettingsView saved = service.save(new MapPresenceService.SettingsRequest(true, Visibility.SELECTED, List.of(1L, 2L, 99L)));
        assertThat(saved.allowedUserIds()).containsExactly(2L);
    }

    @Test
    void stalePositionsAreHidden() {
        MapPresenceService.Position old = new MapPresenceService.Position(1L, "alt", 47, 11, null, null, 0);
        MapPresenceService.Position fresh = new MapPresenceService.Position(2L, "neu", 47, 11, null, null,
                MapPresenceService.STALE_MS);
        MapPresenceService.Rule everyone = new MapPresenceService.Rule(true, Visibility.ALL, Set.of());

        var result = MapPresenceService.visibleFor(3L, List.of(old, fresh), id -> everyone, MapPresenceService.STALE_MS + 1);
        assertThat(result).extracting(MapPresenceService.RiderOnMap::userId).containsExactly(2L);
    }

    @Test
    void peopleListHasNoEmailsAndNotMyself() {
        as(1);
        assertThat(service.people()).extracting(MapPresenceService.Person::username)
                .containsExactly("fahrer2", "fahrer3", "fahrer4");
    }

    @Test
    void invalidPositionIsRejected() {
        share(1, Visibility.ALL);
        assertThatThrownBy(() -> service.report(new MapPresenceService.PositionRequest(95.0, 11.0, null, null, null)))
                .isInstanceOf(ResponseStatusException.class);
    }
}
