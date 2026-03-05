package com.mbr.harreader

class LwcActionTiming {
    final int totalTime
    final int dbTime

    LwcActionTiming(int totalTime, int dbTime) {
        this.totalTime = totalTime
        this.dbTime = dbTime
    }

    @Override
    String toString() {
        "total:${totalTime}-db:${dbTime}"
    }
}
