package com.mbr.harreader

import com.fasterxml.jackson.core.JsonParseException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import de.sstoehr.harreader.model.Har
import de.sstoehr.harreader.model.HarEntry
import de.sstoehr.harreader.model.HarResponse
import de.sstoehr.harreader.model.HttpStatus
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

abstract class BaseHarReader {
    private final static Logger LOG = LoggerFactory.getLogger(BaseHarReader.class)

    HarReaderResult doNormalHarAnalysis(Har har) {
        doNormalHarAnalysis har, null
    }

    HarReaderResult doNormalHarAnalysis(Har har, long threshold) {
        doNormalHarAnalysis har, threshold, null
    }

    HarReaderResult doNormalHarAnalysis(Har har, String pageSuffix) {
        doNormalHarAnalysis har, 500l, null
    }

    abstract HarReaderResult doNormalHarAnalysis(Har har, long threshold, String pageSuffix)

    def calculateTotalTime(HarEntry mainEntry, List<HarEntry> entriesForUrl) {
        calculateTotalTime(mainEntry, entriesForUrl, 500l)
    }

    def calculateTotalTime(HarEntry mainEntry, List<HarEntry> entriesForUrl, long threshold) {
        if (LOG.isDebugEnabled()) {

            LOG.debug "Using threshold ${threshold}ms"

            LOG.debug "Calculating total time for entry: ${mainEntry.pageref}"

            LOG.debug "Main start time: ${getEntryStartTime(mainEntry)} / ${getEntryEndTime(mainEntry)}"


            entriesForUrl.each {
                def label = getLabelForDebug(it)
//                LOG.debug "Entry: ${label} -- ${getEntryStartTime(it)} / ${getEntryEndTime(it)}"
            }
        }

        def latestEntry = mainEntry
        def first = true
        for (def entry : entriesForUrl) {
            def latestEntryEndTime = getEntryEndTime latestEntry
            def currEntryStartTime = getEntryStartTime entry
            def currEntryEndTime = getEntryEndTime entry

            if (currEntryStartTime.isAfter(latestEntryEndTime)) {
                // check by how much, if more than threshold then consider it a click action
                // it's not perfect but should be accurate most of the time
                if (Duration.between(latestEntryEndTime, currEntryStartTime).toMillis() > threshold && !first) {
                    // TODO need to add additional check that the total is not less than the original request time
                    if (LOG.isDebugEnabled()) {
                        def label = getLabelForDebug(entry)
                        LOG.debug "breaking on entry ${label} -- ${getEntryStartTime(entry)} / ${getEntryEndTime(entry)}"
                    }

                    break
                }
            }

            if (currEntryEndTime.isAfter(latestEntryEndTime)) {
                latestEntry = entry
            }
            first = false
        }

        LOG.debug "Overall time: ${getEntryStartTime(mainEntry)} / ${getEntryEndTime(latestEntry)}"

        Duration.between(getEntryStartTime(mainEntry), getEntryEndTime(latestEntry)).toMillis()
    }


    def getLabelForDebug(HarEntry entry) {
        try {
            entry.request.postData ? entry.request.postData.text.substring(0, 128) : entry.request.url
        } catch (Exception e) {
            // for debug only, don't want to crash for a exception during logging - bad practice I know :(
            LOG.error e.message
            LOG.error entry.request.url
        }
    }

    def getEntryStartTime(HarEntry entry) {
        LocalDateTime.ofInstant(entry.startedDateTime.toInstant(), ZoneId.systemDefault()).toLocalTime()
    }

    def getEntryEndTime(HarEntry entry) {
        getEntryStartTime(entry).plus(entry.time, ChronoUnit.MILLIS)
    }

    def idToNumber(String id) {
        assert id.startsWith('page_')
        id.substring(5).toInteger()
    }

    def parseQuery(String query) {
        if (query) {
            query.split('&').collect {
                def parts = it.split('=')
                parts.length >= 2 ? "${parts[0]}:'${parts[1]}'" : ''
            }.findAll { it != '' }.join(';')
        } else 'N/A'
    }

    def formatNumber(def number) {
        if (number && number < 0) 'N/A'
        else number
    }

    def extractTimings(HarResponse harResponse) {
        def timingMap = [:]

        if (harResponse.status == HttpStatus.OK.code && harResponse.content.mimeType.contains('application/json') && harResponse.content.text) {
            try {


                def perf = new ObjectMapper().readValue(harResponse.content.text, JsonNode.class).perfSummary
                if (perf != null) {
                    perf.actions.fieldNames().each {
                        def timings = perf.actions[it]
                        def total = timings['total'] ? timings['total'].asInt() : -1
                        def db = timings['db'] ? timings['db'].asInt() : -1
                        timingMap[it] = new LwcActionTiming(total, db)
                    }
                }
            } catch(JsonParseException e) {
                LOG.error 'JSON Parsing Error: {}', e.getMessage()
                LOG.error 'From JSON content: {}', harResponse.content.text
            }
        }

        timingMap
    }
}
