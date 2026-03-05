package com.mbr.harreader

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import de.sstoehr.harreader.model.Har
import de.sstoehr.harreader.model.HarEntry
import org.apache.commons.text.StringEscapeUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Component
class LwrHarReader extends BaseHarReader {
    private final static Logger LOG = LoggerFactory.getLogger(LwrHarReader.class)

    HarReaderResult doNormalHarAnalysis(Har har, long threshold, String pageSuffix) {
        B2BLEHarReaderResult result = new B2BLEHarReaderResult()

        // headers
        result.page << "Page Ref,URL,Params,Request Count,Content Size,TFFB,Content Load,Onload,Total Time"
        result.entry << "Page Ref,Timestamp,Request Type,Endpoint,User Calls,Managed Package Calls,Internal Calls,Content Size,TFFB,Total Time"

        List<HarEntry> missingData = []

        har.log.pages.sort { a, b -> a.startedDateTime <=> b.startedDateTime }

        har.log.pages.each { p ->
            def pageRef = p.id
            def pageRefLabel = pageRef
            if (pageSuffix) pageRefLabel += pageSuffix

            def fullUrl
            if (p.title.startsWith('https://')) {
                fullUrl = new URL(p.title)
            } else {
                fullUrl = new URL('https://unknown')
            }

            LOG.debug 'Full URL: {}', fullUrl

            def url = fullUrl.path
            def params = parseQuery fullUrl.query

            def allEntryCount = har.log.entries.findAll { e -> e.pageref == pageRef }.size()
            def mainEntry = har.log.entries.find { e -> e.pageref == pageRef && e.request.url == p.title }

            def entriesForUrl = har.log.entries.findAll { e -> e.pageref == pageRef }
                    .findAll { e ->
                        e.request.url.contains(Constants.LWR_APEX_PATH) ||
                                e.request.url.contains(Constants.LWR_CONNECT_PATH)
                    }

            entriesForUrl.sort { a, b -> a.startedDateTime <=> b.startedDateTime }

            if (mainEntry) {
                def totalTime = calculateTotalTime(mainEntry, entriesForUrl, threshold)

                def tffb = formatNumber(mainEntry.timings.wait)
                def contentLoad = p.pageTimings.onContentLoad
                def onLoad = p.pageTimings.onLoad
                def mainSize = (mainEntry.response.content.size / 1000).round()

                result.page << "${pageRefLabel},${url},${params},${allEntryCount},${mainSize},${tffb},${contentLoad},${onLoad},${totalTime}"
            } else {
                result.error << "Missing main entry ${p.id}"
            }

            List<IndividualServerAction> individualServerActions = []

            int entryId = 0

            entriesForUrl.each { harEntry ->
                try {
                    if (harEntry.request.url.contains(Constants.LWR_APEX_PATH)) {
                        def action = parseApexEntry(harEntry, entryId)
                        if (action) {
                            individualServerActions << action

                            def userCalls = action.actionType == ActionType.User ? [action] : []
                            def managedCalls = action.actionType == ActionType.Managed ? [action] : []

                            def timestamp = formatTimestamp(harEntry)
                            def size = (harEntry.response.content.size / 1000).round()

                            result.entry << "${pageRefLabel},${timestamp},Apex,${StringEscapeUtils.escapeCsv(action.className + '.' + action.method)},${generateOutput(userCalls)},${generateOutput(managedCalls)},,${size},${harEntry.timings.wait},${harEntry.time}"
                        } else {
                            missingData << harEntry
                        }
                    } else if (harEntry.request.url.contains(Constants.LWR_CONNECT_PATH)) {
                        def action = parseConnectApiEntry(harEntry, entryId)
                        if (action) {
                            individualServerActions << action

                            def timestamp = formatTimestamp(harEntry)
                            def size = (harEntry.response.content.size / 1000).round()

                            result.entry << "${pageRefLabel},${timestamp},Connect API,${StringEscapeUtils.escapeCsv(action.method)},,,,${size},${harEntry.timings.wait},${harEntry.time}"
                        } else {
                            missingData << harEntry
                        }
                    }
                } catch (Exception e) {
                    LOG.error 'Error processing LWR entry: {}', e.getMessage()
                    missingData << harEntry
                }
                entryId++
            }
            result.individualServerActions = individualServerActions
        }

        result.error << "total missing entries data ${missingData.size()}"
        missingData.each {
            result.error << "Missing data on $it.pageref"
        }
        result
    }

    private IndividualServerAction parseApexEntry(HarEntry harEntry, int entryId) {
        def method = harEntry.request.method.toString()
        String classname
        String methodName
        String namespace
        boolean cacheable

        if (method == 'GET') {
            // GET: classname, method, namespace, cacheable in query params
            def queryParams = parseQueryToMap(new URL(harEntry.request.url).query)
            classname = queryParams['classname'] ?: ''
            methodName = queryParams['method'] ?: ''
            namespace = queryParams['namespace'] ?: ''
            cacheable = Boolean.valueOf(queryParams['cacheable'] ?: 'false')
        } else {
            // POST: JSON body with {namespace, classname, method, cacheable, params}
            def postText = harEntry.request.postData?.text
            if (!postText) return null

            try {
                def mapper = new ObjectMapper()
                def json = mapper.readValue(postText, JsonNode.class)
                classname = json.get('classname')?.asText() ?: ''
                methodName = json.get('method')?.asText() ?: ''
                namespace = json.get('namespace')?.asText() ?: ''
                cacheable = json.get('cacheable')?.asBoolean() ?: false
            } catch (Exception e) {
                LOG.error 'Error parsing LWR Apex POST body: {}', e.getMessage()
                return null
            }
        }

        def actionType = determineActionType(namespace, classname)
        def timing = new LwcActionTiming(harEntry.time as int, -1)

        new IndividualServerAction(entryId, actionType, namespace ?: null, classname, methodName, cacheable, timing)
    }

    private IndividualServerAction parseConnectApiEntry(HarEntry harEntry, int entryId) {
        def url = harEntry.request.url
        def matcher = Constants.LWR_CONNECT_PATH_REGEX.matcher(url)

        String endpoint
        if (matcher.find()) {
            endpoint = matcher.group(1)
        } else {
            // fallback: extract path after the base connect path
            def idx = url.indexOf(Constants.LWR_CONNECT_PATH)
            endpoint = idx >= 0 ? url.substring(idx + Constants.LWR_CONNECT_PATH.length()) : url
        }

        def timing = new LwcActionTiming(harEntry.time as int, -1)

        new IndividualServerAction(entryId, ActionType.Internal, null, 'ConnectAPI', endpoint, false, timing)
    }

    private ActionType determineActionType(String namespace, String classname) {
        // UDD format classnames (e.g. @udd/01pJ9000003mSLP) are user actions
        if (!namespace || classname?.startsWith('@udd/')) {
            return ActionType.User
        }
        ActionType.Managed
    }

    private String generateOutput(List<IndividualServerAction> matchingCalls) {
        if (!matchingCalls) return ''

        def countedCalls = [:]

        matchingCalls.each {
            if (countedCalls.containsKey(it.toString())) {
                countedCalls[it] = countedCalls[it] + 1
            } else {
                countedCalls[it] = 1
            }
        }

        def allCallsOutput = countedCalls.collect { k, v ->
            def res = "Classname: ${k.className} - Method: ${k.method} - Cachebale: ${k.cacheable}, Timing: ${k.timing}"
            if (v > 1) res += "(${v})"
            res
        }.join('\r\n')

        StringEscapeUtils.escapeCsv(allCallsOutput)
    }

    private Map<String, String> parseQueryToMap(String query) {
        if (!query) return [:]
        query.split('&').collectEntries {
            def parts = it.split('=', 2)
            [(URLDecoder.decode(parts[0], 'UTF-8')): parts.length >= 2 ? URLDecoder.decode(parts[1], 'UTF-8') : '']
        }
    }

    private String formatTimestamp(HarEntry harEntry) {
        DateTimeFormatter.ofPattern('HH:mm:ss.SSS').format(
                LocalDateTime.ofInstant(harEntry.startedDateTime.toInstant(), ZoneId.systemDefault()))
    }
}
