# HAR Reader MCP Server

A Spring Boot + Spring AI MCP server that analyzes Salesforce HAR files and returns structured performance results.

The server exposes MCP tools for:
- Analyzing a HAR file from disk
- Analyzing HAR JSON content inline
- Analyzing a ZIP that contains HAR files

## What It Returns

Each analysis returns JSON containing:
- `readerType`
- `threshold`
- `pageAnalysisCsv`
- `entryAnalysisCsv`
- `errors`
- `summary`
- `serverActions` (when available for LE/LWR-style analysis)

## Analysis Modes

Supported `readerType` values:
- `CLASSIC`: B2B Commerce Classic style analysis
- `LE`: Lightning Experience analysis with action classification
- `LWR`: Lightning Web Runtime analysis

## Exposed MCP Tools

Defined in `HarAnalysisService`:
- `analyzeHarFile(filePath, readerType, threshold?)`
- `analyzeHarContent(harContent, readerType, threshold?)`
- `analyzeHarZip(zipFilePath, readerType, threshold?)`

Default `threshold` is `500` ms when omitted.

## Requirements

- Java 21+ (project currently builds on modern JDKs)
- Gradle Wrapper (`./gradlew` is included)

## Build

```bash
./gradlew clean build
```

Build executable jar:

```bash
./gradlew clean bootJar
```

Output jar:
- `build/libs/har-reader-update-1.0-SNAPSHOT.jar`

## Run

Run as an MCP stdio server:

```bash
java -jar build/libs/har-reader-update-1.0-SNAPSHOT.jar
```

The server is configured as non-web and stdio-based in `src/main/resources/application.properties`:
- `spring.main.web-application-type=none`
- `spring.ai.mcp.server.stdio=true`

## Logging

Logback config is in `src/main/resources/logback.xml` and writes to file only.

Default log file:
- `logs/application.log`

To override the log file path, pass a JVM system property used by Logback (if configured as `${LOG_FILE_PATH:-...}`):

```bash
java -DLOG_FILE_PATH=/tmp/har-reader.log -jar build/libs/har-reader-update-1.0-SNAPSHOT.jar
```

## Project Structure

- `src/main/groovy/com/mbr/harreader/mcp/McpServerApp.groovy`: Spring Boot entrypoint
- `src/main/groovy/com/mbr/harreader/mcp/HarAnalysisService.groovy`: MCP tool methods
- `src/main/groovy/com/mbr/harreader/*`: HAR analysis logic
- `src/main/resources/application.properties`: runtime config
- `src/main/resources/logback.xml`: logging config

## Notes

- With stdio transport, MCP protocol traffic uses stdout/stderr by design.
- Application logs are controlled by Logback and written to file.
