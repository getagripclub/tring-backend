package club.getagrip.tring.holiday

import org.springframework.stereotype.Component
import org.w3c.dom.Document
import org.xml.sax.InputSource
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.StringReader
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@Component
class KasiHolidayParser(
    private val mapper: JsonMapper,
) {
    fun parse(body: String): KasiHolidayPage {
        val trimmed = body.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) {
            throw KasiApiException("Empty response from the KASI holiday API")
        }
        // Auth and quota failures come back as XML even when _type=json.
        if (trimmed.startsWith("<")) {
            throw KasiApiException(KasiXmlErrors.describe(trimmed))
        }
        val root =
            try {
                mapper.readTree(trimmed)
            } catch (ex: JacksonException) {
                throw KasiApiException("KASI holiday API returned a response that is not JSON", ex)
            }
        val serviceResponse = root.path("OpenAPI_ServiceResponse")
        if (!serviceResponse.isMissingNode && !serviceResponse.isNull) {
            throw KasiApiException(serviceError(serviceResponse.path("cmmMsgHeader")))
        }
        val header = root.path("response").path("header")
        val resultCode = header.path("resultCode").asString("")
        val resultMsg = header.path("resultMsg").asString("")
        if (resultCode == "03") {
            return KasiHolidayPage(emptyList(), pageNo = 1, numOfRows = 0, totalCount = 0)
        }
        if (resultCode != "00") {
            val detail = resultMsg.ifBlank { "unexpected response" }
            val message =
                if (resultCode.isBlank()) {
                    "KASI response is missing resultCode: $detail"
                } else {
                    "KASI API error $resultCode: $detail"
                }
            throw KasiApiException(message)
        }
        val bodyNode = root.path("response").path("body")
        val items = parseItems(bodyNode.path("items"))
        // A successful response without complete pagination metadata is not a trustworthy snapshot.
        val totalCount = intField(bodyNode, "totalCount")
        val pageNo = intField(bodyNode, "pageNo")
        val numOfRows = intField(bodyNode, "numOfRows")
        if (pageNo < 1 || totalCount < 0 || numOfRows < items.size || totalCount < items.size) {
            throw KasiApiException("KASI response has invalid pagination metadata")
        }
        return KasiHolidayPage(items, pageNo, numOfRows, totalCount)
    }

    private fun parseItems(items: JsonNode): List<KoreanHoliday> {
        if (items.isMissingNode || items.isNull) {
            return emptyList()
        }
        // Zero rows are a string. One row is an object or a one-element array. Several rows are an array.
        if (items.isString) {
            if (items.asString().isBlank()) {
                return emptyList()
            }
            throw KasiApiException("KASI items field was text, expected a list of holidays")
        }
        if (!items.isObject) {
            throw KasiApiException("KASI items field had an unexpected shape")
        }
        return parseItemField(items.path("item"))
    }

    private fun parseItemField(item: JsonNode): List<KoreanHoliday> =
        when {
            item.isMissingNode || item.isNull -> emptyList()
            item.isObject -> listOf(parseItem(item))
            item.isArray -> (0 until item.size()).map { index -> parseItem(item.get(index)) }
            else -> throw KasiApiException("KASI item field had an unexpected shape")
        }

    private fun parseItem(node: JsonNode): KoreanHoliday {
        if (!node.isObject) {
            throw KasiApiException("KASI holiday item was not an object")
        }
        val locdate = intField(node, "locdate")
        try {
            LocalDate.parse(locdate.toString(), DateTimeFormatter.BASIC_ISO_DATE)
        } catch (ex: DateTimeParseException) {
            throw KasiApiException("KASI item has invalid locdate $locdate", ex)
        }
        val isHoliday =
            when (
                node
                    .path("isHoliday")
                    .asString("")
                    .trim()
                    .uppercase()
            ) {
                "Y" -> true
                "N" -> false
                else -> throw KasiApiException("KASI item has invalid isHoliday")
            }
        val dateName = node.path("dateName").asString("").trim()
        if (dateName.isEmpty()) {
            throw KasiApiException("KASI item is missing dateName")
        }
        val dateKind = node.path("dateKind").asString("").trim()
        if (dateKind.isEmpty()) {
            throw KasiApiException("KASI item is missing dateKind")
        }
        return KoreanHoliday(
            locdate = locdate,
            seq = intField(node, "seq"),
            dateName = dateName,
            isHoliday = isHoliday,
            dateKind = dateKind,
        )
    }

    private fun serviceError(header: JsonNode): String {
        val code =
            header
                .path("returnReasonCode")
                .asString("")
                .trim()
                .ifBlank { null }
        val message =
            header
                .path("returnAuthMsg")
                .asString("")
                .trim()
                .ifBlank { null }
                ?: header
                    .path("errMsg")
                    .asString("")
                    .trim()
                    .ifBlank { null }
                ?: "service error"
        return if (code == null) "KASI API error: $message" else "KASI API error $code: $message"
    }

    private fun intField(
        node: JsonNode,
        field: String,
    ): Int {
        val value = node.path(field)
        if ((value.isNumber && !value.isFloatingPointNumber) || value.isString) {
            return value.asString().trim().toIntOrNull()
                ?: throw KasiApiException("KASI item field $field is not a number")
        }
        throw KasiApiException("KASI item is missing $field")
    }
}

internal object KasiXmlErrors {
    fun describe(xml: String): String {
        val document =
            try {
                parse(xml)
            } catch (ex: Exception) {
                return "KASI API returned XML instead of JSON: ${xml.trim().take(300)}"
            }
        val code = text(document, "returnReasonCode") ?: text(document, "resultCode")
        val message =
            text(document, "returnAuthMsg")
                ?: text(document, "resultMsg")
                ?: text(document, "errMsg")
                ?: "XML error response"
        return if (code.isNullOrBlank()) {
            "KASI API error: $message"
        } else {
            "KASI API error $code: $message"
        }
    }

    private fun parse(xml: String): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        runCatching {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        factory.isExpandEntityReferences = false
        runCatching { factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
        runCatching { factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
        return factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    }

    private fun text(
        document: Document,
        tag: String,
    ): String? {
        val nodes = document.getElementsByTagName(tag)
        if (nodes.length == 0) {
            return null
        }
        return nodes
            .item(0)
            .textContent
            .trim()
            .ifBlank { null }
    }
}
