package cn.team.integration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ModeGuard {
    ModeGuard(@Value("${integration.mode}") String mode) {
        if (!"mock".equals(mode))
            throw new IllegalStateException("Only mock is implemented. Enterprise adapters are pending.");
    }
}
