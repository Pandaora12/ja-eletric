package br.pdfleitor.core;

/** O arquivo não é de um tipo que o app abre (ou o conteúdo não bate com o tipo). */
public class InvalidFormat extends UnsupportedOperationException {

    /** Título mostrado ao usuário. */
    public static final String TITLE = "Tipo de documento ou formato inválido";
    /** O mesmo título no estilo dos painéis (segunda linha em destaque). */
    public static final String HEADLINE = "Tipo de documento ou\n*formato inválido*";

    public static final String ACCEPTED = "Formatos aceitos: PDF, Word (.docx), Excel (.xlsx), PowerPoint (.pptx), "
            + "plantas DWG e DXF, ODT, ODS, ODP, RTF, TXT, CSV, HTML e EPUB.";

    public InvalidFormat(String detail) {
        super(detail);
    }

    /** Tipo desconhecido. */
    public static InvalidFormat unknown() {
        return new InvalidFormat("Este arquivo não é compatível com o app. " + ACCEPTED);
    }

    /** Arquivos binários antigos do Office. */
    public static InvalidFormat legacy() {
        return new InvalidFormat("Arquivos antigos do Office 97-2003 (.doc, .xls, .ppt) não são compatíveis. "
                + "Abra no Office ou WPS, salve como .docx, .xlsx ou .pptx e tente de novo.");
    }

    /** A extensão diz uma coisa e o conteúdo é outra (ou o arquivo está corrompido). */
    public static InvalidFormat mismatch(Format f) {
        return new InvalidFormat("O conteúdo deste arquivo não é um " + f.label + " válido. "
                + "Ele pode estar corrompido ou com a extensão errada.");
    }

    /** Tipo conhecido, mas sem leitor (ex.: imagens). */
    public static InvalidFormat noReader(Format f) {
        return new InvalidFormat("Arquivos " + f.label + " não abrem no leitor. " + ACCEPTED
                + (f.isImage() ? " Para transformar a imagem em PDF, use a aba Converter." : ""));
    }
}
