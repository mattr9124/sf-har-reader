package com.mbr.harreader

import com.fasterxml.jackson.core.JsonParseException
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
class B2BLEHarReader extends BaseHarReader {
    private final static Logger LOG = LoggerFactory.getLogger(B2BLEHarReader.class)

    HarReaderResult doNormalHarAnalysis(Har har, long threshold, String pageSuffix) {
        B2BLEHarReaderResult result = new B2BLEHarReaderResult()

        // headers
        result.page << "Page Ref,URL,Params,Request Count,Content Size,TFFB,Content Load,Onload,Total Time"
        result.entry << "Page Ref,Timestamp,Aura URI,User Calls,Managed Package Calls,Internal Calls,Content Size,TFFB,Total Time"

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

            if (params && LOG.isDebugEnabled()) {
                LOG.debug 'Parsed parameters: {}', params
            }

            // TODO review this as it's not relevant this way
            // need to group entries by Aura Page URI - but even that's not so obvious...
            def allEntryCount = har.log.entries.findAll { e -> e.pageref == pageRef }.size()
            def mainEntry = har.log.entries.find { e -> e.pageref == pageRef && e.request.url == p.title }

            def entriesForUrl = har.log.entries.findAll { e -> e.pageref == pageRef }
                    .findAll { e ->
                        e.request.url.contains('apexremote') ||
                                (e.request.url.contains('aura?r='))
                    }

            entriesForUrl.sort { a, b -> a.startedDateTime <=> b.startedDateTime }

            if (mainEntry) {
                def totalTime = calculateTotalTime(mainEntry, entriesForUrl, threshold)

                def tffb = formatNumber(mainEntry.timings.wait)
                def contentLoad = p.pageTimings.onContentLoad
                def onLoad = p.pageTimings.onLoad
                def mainSize = (mainEntry.response.content.size / 1000).round() //kb


                // page details
                result.page << "${pageRefLabel},${url},${params},${allEntryCount},${mainSize},${tffb},${contentLoad},${onLoad},${totalTime}"
            } else {
                result.error << "Missing main entry ${p.id}"
            }

            List<IndividualServerAction> individualServerActions = []

            int entryId = 0

            // now each apex remote
            entriesForUrl.each { harEntry ->
                def mapper = new ObjectMapper()

                if (harEntry.request.postData.text) {

                    def timingData = extractTimings(harEntry.response)

                    def message = decodeValue(harEntry, 'message')
                    def pageUri = decodeValue(harEntry, 'aura.pageURI')

                    if (message && pageUri) {
                        try {
                            def json = mapper.readValue(message, JsonNode.class)


                            def userActions = determineUserActions(json, entryId, timingData)
                            def managedPackageActions = determineManagedPackageCalls(json, entryId, timingData)
                            def internalCalls = determineInternalCalls(json, entryId, timingData)
                            def size = (harEntry.response.content.size / 1000).round()

                            individualServerActions.addAll userActions
                            individualServerActions.addAll managedPackageActions
                            individualServerActions.addAll internalCalls

                            def timestamp = DateTimeFormatter.ofPattern('HH:mm:ss.SSS').format(LocalDateTime.ofInstant(harEntry.startedDateTime.toInstant(), ZoneId.systemDefault()))

                            result.entry << "${pageRefLabel},${timestamp},${pageUri},${generateOutput(userActions)},${generateOutput(managedPackageActions)},${generateOutput(internalCalls)},${size},${harEntry.timings.wait},${harEntry.time}"
                        } catch (JsonParseException e) {
                            LOG.error 'JSON Paring error: {}', e.getMessage()
                            LOG.error 'JSON Message: {}', message
                            missingData << harEntry
                        }
                    } else {
                        LOG.error 'Error decoding value from entry: {}', harEntry
                        missingData << harEntry
                    }

                } else {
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

    private String decodeValue(HarEntry entry, String value) {
        def result = entry.request.postData.params.find { it.name == value }.value
        try {
            URLDecoder.decode result, 'UTF-8'
        } catch(Exception e) {
            LOG.error 'Error decoding "{}" from entry:\n{}', value, entry
            LOG.error 'Skipping...'
        }
    }

    private List<IndividualServerAction> determineUserActions(JsonNode json, int entryId, def timingData) {
        determineApexActionControllerCalls(json, entryId, ActionType.User, false, timingData)
    }

    private List<IndividualServerAction> determineManagedPackageCalls(JsonNode json, int entryId, def timingData) {
        determineApexActionControllerCalls(json, entryId, ActionType.Managed, true, timingData)
    }

    private List<IndividualServerAction> determineApexActionControllerCalls(JsonNode json, int entryId, ActionType actionType, boolean namespace, def timingData) {
        def matchingText = Constants.APEX_ACTION_MATCH
        def matchingCalls = json.actions.findAll {
            it.descriptor.asText() == matchingText
        }.findAll {
            if (namespace) {
                it.params.namespace.asText()
            } else {
                !it.params.namespace.asText()
            }
        }.collect {
            def result = new IndividualServerAction(entryId, actionType, it.params.namespace.asText(), it.params.classname.asText(), it.params.method.asText(),
                    Boolean.valueOf(it.params.cacheable.asText()), timingData[it.id.asText()])
//            result.namespace = it.params.namespace
//            result.className = it.params.classname.asText()
//            result.method = it.params.method.asText()
//            result.cacheable = Boolean.valueOf(it.params.cacheable.asText())
//            result.timing = timingData[it.id.asText()]

            result
//            if (namespace) res = "Namespace: ${it.params.namespace},${res}"
//            def res = "Classname: ${it.params.classname.asText()} - Method: ${it.params.method.asText()} - Cachebale: ${it.params.cacheable.asText()}, Timing: ${timing}"
//            if (namespace) res = "Namespace: ${it.params.namespace},${res}"
//            /*
//            Future use - we can extract specific things out of search query
//             */
////            if (it.params.params != null && it.params.params.searchQuery != null) {
////                println it.params.params.searchQuery
////            }
//            res
        }
        matchingCalls
//        generateOutput(matchingCalls)
    }

    private String generateOutput(List<IndividualServerAction> matchingCalls) {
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

    List<IndividualServerAction> determineInternalCalls(JsonNode json, int entryId, def timingData) {
        def matchingText = 'serviceComponent://'
//        def matchingText = 'serviceComponent://ui.communities.components.aura.components.forceCommunity.commerce'
//        def match2 = 'serviceComponent://ui.interaction.runtime.components.controllers.FlowRuntimeController'
        def matchingCalls = json.actions.findAll {
//            it.descriptor.asText().startsWith(matchingText) || it.descriptor.asText().startsWith(match2)
            it.descriptor.asText().startsWith matchingText
        }.collect {
            def matcher = Constants.SERVICE_COMPONENT_REGEX.matcher it.descriptor.asText()

            def timing = timingData[it.id.asText()]
            matcher.find()

            def className = matcher.group 2
            def action = matcher.group 3
//            def res = "${className}#${action}"



            def method = action


            if (action == 'runInterview') {
                method +=  "#${it.params.flowDevName}"
            } else {
                if (it.params.action) {
                    method += "#${it.params.action}"
                }
            }

            def result = new IndividualServerAction(entryId, ActionType.Internal, null, className, method, false, timingData[it.id.asText()])

            result
        }
        matchingCalls
    }
//
//    IndividualServerAction.Timing parseTiming(String timingData) {
//        if (!timingData) return new IndividualServerAction.Timing(-1, -1)
//
//
//
//    }
}
