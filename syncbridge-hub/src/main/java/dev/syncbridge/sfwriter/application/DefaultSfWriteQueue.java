package dev.syncbridge.sfwriter.application;

import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.port.SfWriteRepository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** {@link SfWriteQueue} on ENT-08 with coalescing (FR-27). */
public class DefaultSfWriteQueue implements SfWriteQueue {

    private final SfWriteRepository writes;

    public DefaultSfWriteQueue(SfWriteRepository writes) {
        this.writes = writes;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public long enqueue(SfWriteRequest request) {
        return writes.upsertPending(request);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean withdraw(String sobject, String recordKey, String originRef) {
        return writes.withdrawPending(sobject, recordKey, originRef);
    }

    @Override
    public boolean pending(String sobject, String recordKey) {
        return writes.hasOpen(sobject, recordKey);
    }
}
