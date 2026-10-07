package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.FavoriteRepository;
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

    public UserService(UserRepository userRepository,
                       RouteRepository routeRepository,
                       RouteRatingRepository ratingRepository,
                       FavoriteRepository favoriteRepository) {
        this.userRepository = userRepository;
        this.routeRepository = routeRepository;
        this.ratingRepository = ratingRepository;
        this.favoriteRepository = favoriteRepository;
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
        ratingRepository.deleteByUserId(id);
        favoriteRepository.deleteByUserId(id);
        routeRepository.detachUser(id);
        userRepository.deleteById(id);
    }
}