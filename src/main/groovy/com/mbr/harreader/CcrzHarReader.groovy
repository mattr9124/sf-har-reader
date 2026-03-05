package com.mbr.harreader

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import de.sstoehr.harreader.model.Har
import de.sstoehr.harreader.model.HarEntry
import de.sstoehr.harreader.model.HarPage
import org.apache.commons.text.StringEscapeUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

@Component
class CcrzHarReader extends BaseHarReader {
    private final static Logger LOG = LoggerFactory.getLogger(CcrzHarReader.class)

    HarReaderResult doNormalHarAnalysis(Har har) {
        doNormalHarAnalysis har, null
    }

    HarReaderResult doNormalHarAnalysis(Har har, long threshold) {
        doNormalHarAnalysis har, threshold, null
    }

    HarReaderResult doNormalHarAnalysis(Har har, String pageSuffix) {
        doNormalHarAnalysis har, 500l, null
    }

    HarReaderResult doNormalHarAnalysis(Har har, long threshold, String pageSuffix) {
        HarReaderResult result = new HarReaderResult()

        // headers
        result.page << "Page Ref,URL,Params,Request Count,Content Size,TFFB,Content Load,Onload,Total Time"
        result.entry << "Page Ref,Root URL,Remote Action,Content Size,TFFB,Total Time"

        List<HarEntry> missingData = []

        har.log.pages.sort { a,b -> a.startedDateTime <=> b.startedDateTime }

//        har.log.pages.sort { a,b -> idToNumber(a.id) <=> idToNumber(b.id) }

        har.log.pages.each { p ->
            def pageRef = p.id
            def pageRefLabel = pageRef
            if (pageSuffix) pageRefLabel += pageSuffix

            def fullUrl = findUrl(p, har.log.entries)

            LOG.debug 'Full URL: {}', fullUrl

            def url
            def params

            if (fullUrl) {
                url = fullUrl.path
                params = parseQuery fullUrl.query
            } else {
                url ='UNKNOWN'
            }

            if (params && LOG.isDebugEnabled()) {
                LOG.debug 'Parsed parameters: {}', params
            }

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

            // now each apex remote
            entriesForUrl.each { ar ->
                def mapper = new ObjectMapper()

                if (ar.request.postData.text) {
                    def actionAndMethod = ''

                    if (ar.request.url.contains('apexremote')) {

                        def json = mapper.readValue(ar.request.postData.text, JsonNode.class)

                        def actions = json.findValues('action')
                        if (actions.size() == 1) {
                            def action = actions.first().textValue()
                            def method = json.findValue('method').asText()
                            actionAndMethod = "${action}#${method}"
                        } else { // combined/buffered request
                            /*
                            This will produce output
                            action1#method1 -- action2#method2 -- actionn#methodn
                             */
                            actionAndMethod = json.collect { it.findValue('action').textValue() + '#' + it.findValue('method').textValue() }.join(' -- ')
                        }

                    } else {
                        def timingData = extractTimings(ar.response)
                        def message = ar.request.postData.params.find { it.name == 'message' }.value
                        def decoded = URLDecoder.decode message, 'UTF-8'

                        def json = mapper.readValue(decoded, JsonNode.class)

                        def descriptorNode = json.actions.find { it.descriptor.asText().startsWith 'apex' }
//                        println descriptorNode

                        if (descriptorNode != null) {

                            def descriptor = descriptorNode.descriptor.asText()

                            def matcher = Constants.AURA_ACTION_REGEX.matcher descriptor

                            matcher.find()

                            def action = matcher.group 1
                            def method = matcher.group 2

                            actionAndMethod = "AURA: ${action}#${method}"
                        } else {
                            actionAndMethod = determineApexActionControllerCalls(json, false, timingData)
                        }
                    }

                    LOG.debug "actionAndMethod : ${actionAndMethod}"

                    if (actionAndMethod) {
                        def size = (ar.response.content.size / 1000).round()

                        result.entry << "${pageRefLabel},${url},${actionAndMethod},${size},${ar.timings.wait},${ar.time}"
                    } else {

                    }

                } else {
                    missingData << ar
                }
            }


        }
        result.error << "total missing entries data ${missingData.size()}"

        missingData.each {
            result.error << "Missing data on $it.pageref"
        }

        result
    }

    private String determineApexActionControllerCalls(JsonNode json, boolean namespace, def timingData) {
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
            def timing = timingData[it.id.asText()]
            def res = "${it.params.classname.asText()}#${it.params.method.asText()}#${timing}"

            res
        }

        generateOutput(matchingCalls)
    }

    private String generateOutput(List<GString> matchingCalls) {
        def countedCalls = [:]

        matchingCalls.each {
            if (countedCalls.containsKey(it.toString())) {
                countedCalls[it] = countedCalls[it] + 1
            } else {
                countedCalls[it] = 1
            }
        }


        def allCallsOutput = countedCalls.collect { k, v ->
            def res = k
            if (v > 1) res += "(${v})"
            res
        }.join(' -- ')

        StringEscapeUtils.escapeCsv(allCallsOutput)
    }

    URL findUrl(HarPage harPage, List<HarEntry> harEntries) {
        def entry = harEntries.find { it.pageref == harPage.id }

        if (entry) {
            return new URL(entry.request.url)
        }
        null
    }
}

