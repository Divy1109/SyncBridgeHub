// ADR-0008: a won Opportunity becomes one SB_Order_Submitted__e; the logic lives in the handler.
trigger OpportunityTrigger on Opportunity (before update, after update) {
    if (Trigger.isBefore) {
        OpportunityTriggerHandler.beforeUpdate(Trigger.new, Trigger.oldMap);
    } else {
        OpportunityTriggerHandler.afterUpdate(Trigger.new, Trigger.oldMap);
    }
}
