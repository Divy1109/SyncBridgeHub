package dev.syncbridge.platform.application;

import dev.syncbridge.platform.api.OpsCommands;
import dev.syncbridge.platform.port.OpsCommandRepository;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** ENT-19 idempotency keys (TX-09): lock level 1 of docs/13 §2.2, taken before anything else the mutation locks. */
@Service
class OpsCommandService implements OpsCommands {

    private final OpsCommandRepository commands;

    OpsCommandService(OpsCommandRepository commands) {
        this.commands = commands;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Claim claim(String principal, UUID key, String endpoint, byte[] requestHash) {
        if (commands.insertOrRenewExpired(principal, key, endpoint, requestHash)) {
            return new Claimed();
        }
        OpsCommandRepository.Stored s = commands.find(principal, key).orElseThrow();
        if (!s.endpoint().equals(endpoint) || !Arrays.equals(s.requestHash(), requestHash)) {
            return new Reused();
        }
        if ("IN_PROGRESS".equals(s.status())) {
            return new InProgress(); // a two-phase mutation still running (or crashed less than 10 minutes ago)
        }
        if (s.responseStatus() == null || s.responseBody() == null) {
            throw new IllegalStateException("ops_command " + key + " is " + s.status() + " without a response");
        }
        return new Replay(s.responseStatus(), s.responseBody());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(String principal, UUID key, int status, String body) {
        commands.complete(principal, key, status, body);
    }

    @Override
    @Transactional
    public void release(String principal, UUID key) {
        commands.deleteInProgress(principal, key);
    }

    @Override
    @Transactional
    public int purgeExpired() {
        return commands.deleteExpired();
    }
}
