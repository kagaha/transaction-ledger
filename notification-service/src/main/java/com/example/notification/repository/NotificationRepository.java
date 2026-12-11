package com.example.notification.repository;

import com.example.notification.entity.Notification;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    boolean existsByEventIdAndAccountId(String eventId, Long accountId);

    /** The oldest notifications with the given status (status is the text of NotificationStatus). */
    List<Notification> findTop50ByStatusOrderByIdAsc(String status);
}
