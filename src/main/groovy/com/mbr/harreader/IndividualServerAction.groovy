package com.mbr.harreader

class IndividualServerAction {
    final int entryId
    final ActionType actionType
    final String namespace
    final String className
    final String method
    final boolean cacheable
    final LwcActionTiming timing

    IndividualServerAction(int entryId, ActionType actionType, String namespace, String className, String method, boolean cacheable, LwcActionTiming timing) {
        this.entryId = entryId
        this.actionType = actionType
        this.namespace = namespace
        this.className = className
        this.method = method
        this.cacheable = cacheable
        this.timing = timing
    }
}
