package com.hedge.user;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, Long> {

    // DB가 대소문자를 구분하지 않아 가입할 때와 다르게 입력해도 찾음
    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);
}
