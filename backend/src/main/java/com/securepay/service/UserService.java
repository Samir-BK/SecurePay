package com.securepay.service;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.securepay.dto.response.UserResponse;
import com.securepay.entity.User;
import com.securepay.exception.UserNotFoundException;
import com.securepay.mapper.UserMapper;
import com.securepay.repository.UserRepository;

@Service
public class UserService {

    private final UserRepository userRepository;

    public UserService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public UserResponse getUserById(UUID userId) {

        User user = userRepository.findById(userId)
                .orElseThrow(UserNotFoundException::new);

        return UserMapper.toResponse(user);
    }
}