package com.mbr.harreader.mcp

import com.fasterxml.jackson.databind.ObjectMapper
import com.mbr.harreader.B2BLEHarReader
import com.mbr.harreader.B2BLEHarReaderResult
import com.mbr.harreader.CcrzHarReader
import com.mbr.harreader.HarReaderResult
import com.mbr.harreader.LwrHarReader
import com.mbr.harreader.ReaderType
import de.sstoehr.harreader.HarReader
import de.sstoehr.harreader.model.Har
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.ai.tool.annotation.Tool
import org.springframework.ai.tool.annotation.ToolParam
import org.springframework.stereotype.Service

import java.util.zip.ZipInputStream

@Service
class HarAnalysisService {
    private static final Logger LOG = LoggerFactory.getLogger(HarAnalysisService)
    private static final ObjectMapper MAPPER = new ObjectMapper()

    private final CcrzHarReader ccrzHarReader = new CcrzHarReader()
    private final B2BLEHarReader b2BLEHarReader = new B2BLEHarReader()
    private final LwrHarReader lwrHarReader = new LwrHarReader()

    @Tool(description = 'Analyze a HAR (HTTP Archive) file from a file path for Salesforce B2B Commerce performance. Returns page metrics, request details, and server action breakdowns as CSV and JSON.')
    String analyzeHarFile(
            @ToolParam(description = 'Absolute path to the .har file to analyze') String filePath,
            @ToolParam(description = 'Analysis mode: CLASSIC (B2B Commerce Classic with Apex Remote/Aura), LE (Lightning Experience with action type classification), or LWR (Lightning Web Runtime with Apex execute and Connect API)') String readerType,
            @ToolParam(description = 'Threshold in milliseconds to distinguish user clicks from automatic follow-on requests (default 500). Requests arriving after this gap from the previous response are considered new user actions and excluded from page load time.', required = false) Long threshold
    ) {
        LOG.info 'analyzeHarFile called: filePath={}, readerType={}, threshold={}', filePath, readerType, threshold

        def file = new File(filePath)
        if (!file.exists()) {
            return MAPPER.writeValueAsString([error: "File not found: ${filePath}".toString()])
        }

        def harReader = new HarReader()
        def har = harReader.readFromFile(file)

        def effectiveThreshold = threshold ?: 500L
        def type = ReaderType.valueOf(readerType.toUpperCase())

        def result = runAnalysis(har, type, effectiveThreshold)
        formatResult(result, type, effectiveThreshold)
    }

    @Tool(description = 'Analyze HAR (HTTP Archive) content provided as inline JSON string for Salesforce B2B Commerce performance. Returns page metrics, request details, and server action breakdowns as CSV and JSON.')
    String analyzeHarContent(
            @ToolParam(description = 'The HAR file content as a JSON string') String harContent,
            @ToolParam(description = 'Analysis mode: CLASSIC (B2B Commerce Classic with Apex Remote/Aura), LE (Lightning Experience with action type classification), or LWR (Lightning Web Runtime with Apex execute and Connect API)') String readerType,
            @ToolParam(description = 'Threshold in milliseconds to distinguish user clicks from automatic follow-on requests (default 500). Requests arriving after this gap from the previous response are considered new user actions and excluded from page load time.', required = false) Long threshold
    ) {
        LOG.info 'analyzeHarContent called: readerType={}, threshold={}, contentLength={}', readerType, threshold, harContent?.length()

        analyzeHarString(harContent, readerType, threshold)
    }

    @Tool(description = 'Analyze all HAR files inside a ZIP archive for Salesforce B2B Commerce performance. Extracts the first .har file from the ZIP, then returns page metrics, request details, and server action breakdowns as CSV and JSON.')
    String analyzeHarZip(
            @ToolParam(description = 'Absolute path to the .zip file containing one or more .har files') String zipFilePath,
            @ToolParam(description = 'Analysis mode: CLASSIC (B2B Commerce Classic with Apex Remote/Aura), LE (Lightning Experience with action type classification), or LWR (Lightning Web Runtime with Apex execute and Connect API)') String readerType,
            @ToolParam(description = 'Threshold in milliseconds to distinguish user clicks from automatic follow-on requests (default 500). Requests arriving after this gap from the previous response are considered new user actions and excluded from page load time.', required = false) Long threshold
    ) {
        LOG.info 'analyzeHarZip called: zipFilePath={}, readerType={}, threshold={}', zipFilePath, readerType, threshold

        def file = new File(zipFilePath)
        if (!file.exists()) {
            return MAPPER.writeValueAsString([error: "File not found: ${zipFilePath}".toString()])
        }

        def harContent = extractHarFromZip(new FileInputStream(file))
        if (!harContent) {
            return MAPPER.writeValueAsString([error: "No .har file found in ZIP: ${zipFilePath}".toString()])
        }

        analyzeHarString(harContent, readerType, threshold)
    }

    private String analyzeHarString(String harContent, String readerType, Long threshold) {
        def harReader = new HarReader()
        def har = harReader.readFromString(harContent)

        def effectiveThreshold = threshold ?: 500L
        def type = ReaderType.valueOf(readerType.toUpperCase())

        def result = runAnalysis(har, type, effectiveThreshold)
        formatResult(result, type, effectiveThreshold)
    }

    private HarReaderResult runAnalysis(Har har, ReaderType type, long threshold) {
        switch (type) {
            case ReaderType.LE:
                return b2BLEHarReader.doNormalHarAnalysis(har, threshold)
            case ReaderType.LWR:
                return lwrHarReader.doNormalHarAnalysis(har, threshold)
            default:
                return ccrzHarReader.doNormalHarAnalysis(har, threshold)
        }
    }

    private String formatResult(HarReaderResult result, ReaderType type, long threshold) {
        def output = [
            readerType: type.name(),
            threshold: threshold,
            pageAnalysisCsv: result.page.join('\n'),
            entryAnalysisCsv: result.entry.join('\n'),
            errors: result.error as List,
            summary: [
                totalPages: result.page.size() - 1, // minus header
                totalEntries: result.entry.size() - 1, // minus header
                totalServerActions: 0
            ]
        ]

        if (result instanceof B2BLEHarReaderResult && result.individualServerActions) {
            output.serverActions = result.individualServerActions.collect { action ->
                [
                    entryId: action.entryId,
                    actionType: action.actionType?.name(),
                    namespace: action.namespace,
                    className: action.className,
                    method: action.method,
                    cacheable: action.cacheable,
                    totalTime: action.timing?.totalTime,
                    dbTime: action.timing?.dbTime
                ]
            }
            output.summary.totalServerActions = result.individualServerActions.size()
        }

        MAPPER.writeValueAsString(output)
    }

    private String extractHarFromZip(InputStream inputStream) {
        def zis = new ZipInputStream(new BufferedInputStream(inputStream))
        def output = new ByteArrayOutputStream()

        try {
            def ze = zis.nextEntry
            while (ze != null) {
                if (ze.name.toLowerCase().endsWith('har')) {
                    byte[] buffer = new byte[2048]
                    int len
                    while ((len = zis.read(buffer)) > 0) {
                        output.write(buffer, 0, len)
                    }
                    zis.closeEntry()
                    return new String(output.toByteArray())
                }
                zis.closeEntry()
                ze = zis.nextEntry
            }
        } finally {
            zis.close()
        }

        null
    }
}
