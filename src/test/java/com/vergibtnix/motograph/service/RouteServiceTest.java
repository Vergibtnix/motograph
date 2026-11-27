package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.ClubRouteRepository;
import com.vergibtnix.motograph.repository.FavoriteRepository;
import com.vergibtnix.motograph.repository.TripRepository;
import com.vergibtnix.motograph.repository.RideRepository;
import com.vergibtnix.motograph.repository.RouteRatingRepository;
import com.vergibtnix.motograph.repository.RouteRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RouteServiceTest {

    @Mock RouteRepository routeRepository;
    @Mock RouteRatingRepository ratingRepository;
    @Mock FavoriteRepository favoriteRepository;
    @Mock RideRepository rideRepository;
    @Mock CurrentUserService currentUserService;
    @Mock TripRepository tripRepository;
    @Mock ClubRouteRepository clubRouteRepository;

    @InjectMocks RouteService routeService;

    @Test
    void createRouteAssignsCurrentUserWhenNoneGiven() {
        User me = new User("lucas", "lucas@example.org", null);
        when(currentUserService.getCurrentUser()).thenReturn(me);
        when(routeRepository.save(any(Route.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Route saved = routeService.createRoute(new Route("Feierabendrunde", 84.5, 900, null));

        assertThat(saved.getUser()).isSameAs(me);
        assertThat(saved.getName()).isEqualTo("Feierabendrunde");
        verify(routeRepository).save(saved);
    }

    @Test
    void createRouteKeepsExplicitUser() {
        User other = new User("anna", null, null);
        when(routeRepository.save(any(Route.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Route saved = routeService.createRoute(new Route("Annas Tour", 50, 300, other));

        assertThat(saved.getUser()).isSameAs(other);
        verifyNoInteractions(currentUserService);
    }

    @Test
    void getRouteByIdReturnsRoute() {
        Route route = new Route("Pässe", 210, 4200, null);
        when(routeRepository.findById(7L)).thenReturn(Optional.of(route));

        assertThat(routeService.getRouteById(7L)).isSameAs(route);
    }

    @Test
    void getRouteByIdFailsForUnknownId() {
        when(routeRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> routeService.getRouteById(99L))
                .hasMessageContaining("99");
    }

    @Test
    void getAllRoutesDelegatesToRepository() {
        List<Route> routes = List.of(new Route("A", 1, 0, null), new Route("B", 2, 0, null));
        when(routeRepository.findAll()).thenReturn(routes);

        assertThat(routeService.getAllRoutes()).containsExactlyElementsOf(routes);
    }

    /** Erst alles loesen, was auf die Route zeigt, sonst scheitert das Loeschen an Fremdschluesseln. */
    @Test
    void deleteRouteRemovesDependentsBeforeRoute() {
        routeService.deleteRoute(5L);

        InOrder order = inOrder(ratingRepository, favoriteRepository, rideRepository, tripRepository,
                clubRouteRepository, routeRepository);
        order.verify(ratingRepository).deleteByRouteId(5L);
        order.verify(favoriteRepository).deleteByRouteId(5L);
        order.verify(rideRepository).detachRoute(5L);
        order.verify(tripRepository).detachRoute(5L);
        order.verify(tripRepository).detachSharedRoute(5L);
        order.verify(clubRouteRepository).deleteByRouteId(5L);
        order.verify(routeRepository).deleteById(5L);
        order.verifyNoMoreInteractions();
    }
}
