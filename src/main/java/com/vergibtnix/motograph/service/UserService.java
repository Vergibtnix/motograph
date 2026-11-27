package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.FavoriteRepository;
import com.vergibtnix.motograph.repository.PushSubscriptionRepository;
import com.vergibtnix.motograph.repository.RideCommentRepository;
import com.vergibtnix.motograph.repository.RideInvitationRepository;
import com.vergibtnix.motograph.repository.RideParticipantRepository;
import com.vergibtnix.motograph.repository.RideRepository;
import com.vergibtnix.motograph.repository.RouteRatingRepository;
import com.vergibtnix.motograph.repository.RouteRepository;
import com.vergibtnix.motograph.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class UserService {

    private final UserRepository userRepository;
    private final RouteRepository routeRepository;
    private final RouteRatingRepository ratingRepository;
    private final FavoriteRepository favoriteRepository;
    private final RideRepository rideRepository;
    private final RideParticipantRepository participantRepository;
    private final RideCommentRepository commentRepository;
    private final PushSubscriptionRepository pushRepository;
    private final MapPresenceService presenceService;
    private final RideInvitationRepository invitationRepository;
    private final RideService rideService;
    private final UserDataService userDataService;

    public UserService(UserRepository userRepository,
                       RouteRepository routeRepository,
                       RouteRatingRepository ratingRepository,
                       FavoriteRepository favoriteRepository,
                       RideRepository rideRepository,
                       RideParticipantRepository participantRepository,
                       RideCommentRepository commentRepository,
                       PushSubscriptionRepository pushRepository,
                       MapPresenceService presenceService,
                       RideInvitationRepository invitationRepository,
                       RideService rideService,
                       UserDataService userDataService) {
        this.rideService = rideService;
        this.userDataService = userDataService;
        this.presenceService = presenceService;
        this.invitationRepository = invitationRepository;
        this.commentRepository = commentRepository;
        this.pushRepository = pushRepository;
        this.userRepository = userRepository;
        this.routeRepository = routeRepository;
        this.ratingRepository = ratingRepository;
        this.favoriteRepository = favoriteRepository;
        this.rideRepository = rideRepository;
        this.participantRepository = participantRepository;
    }

    public List<User> getAllUsers() {
        return userRepository.findAll();
    }

    public User getUserById(Long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("User not found: " + id));
    }

    public User createUser(User user) {
        return userRepository.save(user);
    }

    @Transactional
    public void deleteUser(Long id) {
        // Profil, Motorraeder, Fahrten, Fotos, Hinweise, Clubs
        userDataService.deleteAll(id);
        ratingRepository.deleteByUserId(id);
        favoriteRepository.deleteByUserId(id);
        participantRepository.deleteByUserId(id);
        invitationRepository.deleteByUserId(id);
        commentRepository.deleteByUserId(id);
        pushRepository.deleteByUserId(id);
        presenceService.forgetUser(id);
        // Ausfahrten ohne Organisator ergeben keinen Sinn -> mit allen Zusagen und Kommentaren loeschen
        for (Ride ride : rideRepository.findByOrganizerId(id)) {
            rideService.deleteWithData(ride);
        }
        routeRepository.detachUser(id);
        userRepository.deleteById(id);
    }
}