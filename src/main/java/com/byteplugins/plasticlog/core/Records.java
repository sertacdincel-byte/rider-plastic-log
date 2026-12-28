package com.byteplugins.plasticlog.core;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads the XML of "cm find": a list of flat records. XML because comments can span lines. */
final class Records {
    private Records() {}

    static List<Map<String, String>> parse(String xml) throws CmException {
        XMLInputFactory f = XMLInputFactory.newDefaultFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        List<Map<String, String>> records = new ArrayList<>();
        try {
            XMLStreamReader r = f.createXMLStreamReader(new StringReader(clean(xml)));
            int depth = 0;
            Map<String, String> record = null;
            StringBuilder text = new StringBuilder();
            while (r.hasNext()) {
                switch (r.next()) {
                    case XMLStreamConstants.START_ELEMENT -> {
                        if (++depth == 2) records.add(record = new HashMap<>());
                        text.setLength(0);
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> text.append(r.getText());
                    case XMLStreamConstants.END_ELEMENT -> {
                        if (depth-- == 3) record.put(r.getLocalName(), text.toString());
                    }
                    default -> {}
                }
            }
            return records;
        } catch (XMLStreamException e) {
            throw new CmException("Cannot read the answer of cm: " + e.getMessage(), e);
        }
    }

    /** Comments may hold control characters, which XML does not allow, written out or as references. */
    private static String clean(String xml) {
        String s = xml.startsWith("\uFEFF") ? xml.substring(1) : xml;
        return s.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\uFFFE\\uFFFF]|&#(?:[0-8]|1[124-9]|2[0-9]|3[01]|x0*(?:[0-8bBcCeEfF]|1[0-9a-fA-F]));", "");
    }
}
