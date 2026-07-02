package com.trading.app.event

import com.trading.app.entity.User
import org.springframework.context.ApplicationEvent

class UserDeletedEvent extends ApplicationEvent {
    final User user
    final Long deletedBy  // admin user ID

    UserDeletedEvent(Object source, User user, Long deletedBy) {
        super(source)
        this.user = user
        this.deletedBy = deletedBy
    }
}
