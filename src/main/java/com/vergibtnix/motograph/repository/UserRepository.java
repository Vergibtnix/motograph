package com.vergibtnix.motograph.repository;

import com.vergibtnix.motograph.model.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface UserRepository extends JpaRepository<User, Long> {

    // Optional: später für Login
    User findByUsername(String username);
}
