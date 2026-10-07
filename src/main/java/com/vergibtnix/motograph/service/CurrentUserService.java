package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.UserRepository;
import org.springframework.stereotype.Service;

@Service
public class CurrentUserService {

    private final UserRepository userRepository;

    public CurrentUserService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    public User getCurrentUser() {
        return userRepository.findByUsername("guest")
                .orElseGet(() -> userRepository.save(new User("guest", "guest@motograph.local", "-")));
    }
}