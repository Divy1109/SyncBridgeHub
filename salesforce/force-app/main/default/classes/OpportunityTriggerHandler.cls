/**
 * ADR-0008 §1, BR-01, BR-12: finds the Opportunities whose update moves them into a won stage (IsWon false → true).
 * Before update it marks them PENDING with a new correlation ID; after update it hands them to the publisher in one
 * call. Bulk-safe: one stage query per transaction and no query or DML per record.
 */
public with sharing class OpportunityTriggerHandler {

    public static final String PENDING = 'PENDING';

    private static Map<String, Boolean> wonByStage;

    public static void beforeUpdate(List<Opportunity> records, Map<Id, Opportunity> oldMap) {
        for (Opportunity opp : wonNow(records, oldMap)) {
            opp.SB_Sync_Status__c = PENDING; // BR-12: Apex owns PENDING, the hub never writes it
            opp.SB_Correlation_Id__c = UUID.randomUUID().toString();
            opp.SB_Sync_Message__c = null;
        }
    }

    public static void afterUpdate(List<Opportunity> records, Map<Id, Opportunity> oldMap) {
        List<Opportunity> won = wonNow(records, oldMap);
        if (!won.isEmpty()) {
            OrderSubmissionPublisher.publish(won);
        }
    }

    /** BR-01: the transition into a won stage only; a later edit of a won Opportunity is not a new win. */
    @TestVisible
    static List<Opportunity> wonNow(List<Opportunity> records, Map<Id, Opportunity> oldMap) {
        List<Opportunity> won = new List<Opportunity>();
        for (Opportunity opp : records) {
            Opportunity old = oldMap.get(opp.Id);
            if (isWonStage(opp.StageName) && (old == null || !isWonStage(old.StageName))) {
                won.add(opp);
            }
        }
        return won;
    }

    /**
     * Stage → IsWon from OpportunityStage, because the IsWon field is not yet recalculated in a before-update
     * trigger when the stage changes.
     */
    private static Boolean isWonStage(String stageName) {
        if (wonByStage == null) {
            wonByStage = new Map<String, Boolean>();
            for (OpportunityStage stage : [SELECT ApiName, IsWon FROM OpportunityStage]) {
                wonByStage.put(stage.ApiName, stage.IsWon);
            }
        }
        return stageName != null && wonByStage.get(stageName) == true;
    }
}
