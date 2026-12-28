package dev.syncbridge.recon.application;

import dev.syncbridge.recon.domain.ReconDiff;
import dev.syncbridge.recon.port.ReconRepository;
import dev.syncbridge.sfwriter.api.SfWriteOutcome;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sfwriter.port.SfWriteOutcomeListener;
import java.util.Set;
import java.util.UUID;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The writer's outcome of a repair write (WF-08, lock level 8 after the writer's own rows): success moves the diff to
 * {@code REPAIR_APPLIED} for verification, failure to {@code REPAIR_FAILED}. Conditional on the diff still being
 * queued, so a repeated outcome changes nothing.
 */
public class ReconWriteOutcomes implements SfWriteOutcomeListener {

    private static final String PREFIX = "recon:";

    private final ReconRepository repo;

    public ReconWriteOutcomes(ReconRepository repo) {
        this.repo = repo;
    }

    @Override
    public Set<WriteOrigin.Kind> origins() {
        return Set.of(WriteOrigin.Kind.RECON);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void onWriteOutcome(SfWriteOutcome outcome) {
        String ref = outcome.origin().ref();
        if (!ref.startsWith(PREFIX)) {
            return;
        }
        UUID diff = UUID.fromString(ref.substring(PREFIX.length()));
        if (outcome.status() == SfWriteOutcome.Status.SUCCEEDED) {
            repo.changeStatus(diff, ReconDiff.Status.REPAIR_QUEUED, ReconDiff.Status.REPAIR_APPLIED, null, null, null,
                    null);
        } else {
            // FC-46: Salesforce's code and (already masked) message, not over the operator's reason
            repo.repairWriteFailed(diff, outcome.errorCode(), outcome.errorMessage());
        }
    }
}
