package br.com.sankhya.personalizacoes.acoes;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.*;

import org.apache.poi.ss.usermodel.*;

import org.springframework.jdbc.support.JdbcUtils;

import br.com.sankhya.extensions.actionbutton.AcaoRotinaJava;
import br.com.sankhya.extensions.actionbutton.ContextoAcao;
import br.com.sankhya.jape.EntityFacade;
import br.com.sankhya.jape.core.JapeSession;
import br.com.sankhya.jape.core.JapeSession.SessionHandle;
import br.com.sankhya.jape.dao.JdbcWrapper;
import br.com.sankhya.jape.sql.NativeSql;
import br.com.sankhya.jape.wrapper.JapeFactory;
import br.com.sankhya.jape.wrapper.JapeWrapper;
import br.com.sankhya.modelcore.MGEModelException;
import br.com.sankhya.modelcore.util.EntityFacadeFactory;

public class ImportarPlanilhaOS implements AcaoRotinaJava {

    @Override
    public void doAction(ContextoAcao ctx) throws Exception {

        JdbcWrapper jdbc = null;
        SessionHandle hnd = null;
        ResultSet rset = null;

        BigDecimal codimp = (BigDecimal) ctx.getLinhas()[0].getCampo("CODIMP");

        try {
            hnd = JapeSession.open();
            hnd.setFindersMaxRows(-1);

            EntityFacade entity = EntityFacadeFactory.getDWFFacade();
            jdbc = entity.getJdbcWrapper();
            jdbc.openSession();

            byte[] arquivo = obterArquivoImportador(jdbc, codimp);

            if (arquivo == null || arquivo.length == 0) {
                throw new MGEModelException("Arquivo não encontrado ou vazio.");
            }

            Iterator<Row> planilha = getPlanilha(arquivo);

	         if (planilha.hasNext()) planilha.next();
	
	         if (planilha.hasNext()) planilha.next();
	
	         Row headerRow = planilha.next();
         
            if (!planilha.hasNext()) {
                throw new MGEModelException("Planilha vazia.");
            }
            Map<String, Integer> headerMap = new HashMap<>();

            for (Cell cell : headerRow) {
                if (cell != null && cell.getCellType() == Cell.CELL_TYPE_STRING) {
                    headerMap.put(normaliza(cell.getStringCellValue()), cell.getColumnIndex());
                }
            }

            List<Map<String, Object>> dadosList = new ArrayList<>();
            List<String> erros = new ArrayList<>();

            while (planilha.hasNext()) {

                Row row = planilha.next();
                if (isRowEmpty(row)) continue;

                int linha = row.getRowNum() + 1;

                Map<String, Object> dados = new HashMap<>();
                List<String> errosLinha = new ArrayList<>();

                processaBigDecimal(row, headerMap, "Núm. OS", dados, errosLinha, linha, "NUMOS");
                processaBigDecimal(row, headerMap, "Sub-OS", dados, errosLinha, linha, "NUMSUBOS");
                processaBigDecimal(row, headerMap, "Cód. Usuário Executante", dados, errosLinha, linha, "CODUSUSOLICITANTE");
                processaBigDecimal(row, headerMap, "Cód. Parceiro", dados, errosLinha, linha, "CODPARC");

                processaData(row, headerMap, "Dt execução", dados, errosLinha, linha);

                processaHora(row, headerMap, "Hora Inicial", dados, errosLinha, linha, "HRINI");
                processaHora(row, headerMap, "Hora Final", dados, errosLinha, linha, "HRFIN");
                processaHora(row, headerMap, "Intervalo", dados, errosLinha, linha, "INTERVALO");
                processaHora(row, headerMap, "Qtd. Horas", dados, errosLinha, linha, "QTDHORAS");
                
                processaTexto(row, headerMap, "Solução", dados, errosLinha, linha, "SOLUCAO");

                validarLinha(dados, errosLinha, linha);

                if (errosLinha.isEmpty()) {
                    dadosList.add(dados);
                } else {
                    erros.addAll(errosLinha);
                }
            }

            System.out.println("Registros válidos: " + dadosList.size());

            if (!erros.isEmpty()) {
                for (String erro : erros) {
                    ctx.mostraErro(erro);
                }
                return;
            }

            if (dadosList.isEmpty()) {
                throw new MGEModelException("Nenhum registro válido encontrado na planilha.");
            }

            JapeWrapper dao = JapeFactory.dao("AD_ORDENSSERVICO");

            for (Map<String, Object> d : dadosList) {
            	BigDecimal codUsuMatriz = (BigDecimal) d.get("CODUSUSOLICITANTE");
            	BigDecimal codParcMatriz = (BigDecimal) d.get("CODPARC");

            	BigDecimal codUsuLocal = buscarCodUsu(jdbc, codUsuMatriz);
            	BigDecimal codParcLocal = buscarCodParc(jdbc, codParcMatriz);

            	dao.create()
            	    .set("CODIMP", codimp)
            	    .set("NUMOS", d.get("NUMOS"))
            	    .set("NUMSUBOS", d.get("NUMSUBOS"))
            	    .set("CODUSUSOLICITANTE", codUsuLocal)
            	    .set("DTEXECUCAO", d.get("DTEXECUCAO"))
            	    .set("HRINI", d.get("HRINI"))
            	    .set("HRFIN", d.get("HRFIN"))
            	    .set("INTERVALO", d.get("INTERVALO"))
            	    .set("QTDHORAS", d.get("QTDHORAS"))
            	    .set("CODPARC", codParcLocal)
            	    .set("SOLUCAO", d.get("SOLUCAO"))
            	    .save();
            }

            ctx.setMensagemRetorno("Importação realizada com sucesso! Registros: " + dadosList.size());

        } catch (Exception e) {
            MGEModelException.throwMe(e);
        } finally {
            JdbcUtils.closeResultSet(rset);
            JdbcWrapper.closeSession(jdbc);
            JapeSession.close(hnd);
        }
    }

    // ================= AUXILIARES =================

    private String normaliza(String txt) {
        return txt.toUpperCase()
                .replace(".", "")
                .replace(" ", "")
                .replace("Ó", "O")
                .replace("Ú", "U")
                .replace("Ç", "C")
                .replace("Ã", "A");
    }

    private void processaBigDecimal(Row row, Map<String, Integer> map, String col,
                                   Map<String, Object> dados, List<String> erros,
                                   int linha, String destino) {

        try {
            Integer idx = map.get(normaliza(col));
            Cell cell = row.getCell(idx);

            if (cell == null) {
                erros.add("Linha " + linha + ": " + col + " vazio.");
                return;
            }

            BigDecimal val = new BigDecimal(cell.toString().replace(",", "."));
            dados.put(destino, val);

        } catch (Exception e) {
            erros.add("Erro linha " + linha + " campo " + col);
        }
    }

    private void processaData(Row row, Map<String, Integer> map, String col,
                             Map<String, Object> dados, List<String> erros, int linha) {

        try {
            Integer idx = map.get(normaliza(col));
            Cell cell = row.getCell(idx);

            if (cell != null && cell.getCellType() == Cell.CELL_TYPE_NUMERIC) {
                dados.put("DTEXECUCAO", new Timestamp(cell.getDateCellValue().getTime()));
            } else {
                erros.add("Linha " + linha + ": data inválida.");
            }

        } catch (Exception e) {
            erros.add("Erro data linha " + linha);
        }
    }

    private void processaHora(Row row, Map<String, Integer> map, String col,
            Map<String, Object> dados, List<String> erros,
            int linha, String destino) {

try {
Integer idx = map.get(normaliza(col));

if (idx == null) {
erros.add("Linha " + linha + ": coluna " + col + " não encontrada.");
return;
}

Cell cell = row.getCell(idx);

if (cell == null) {
erros.add("Linha " + linha + ": " + col + " vazio.");
return;
}

String valor = cell.toString().trim();

int total;

if (valor.contains(":")) {

String[] partes = valor.split(":");

int horas   = Integer.parseInt(partes[0]);
int minutos = Integer.parseInt(partes[1]);

if (minutos > 59) {
    erros.add("Linha " + linha + ": " + col + " possui minutos inválidos (" + minutos + "). Valor rejeitado.");
    return;
}

total = (horas * 100) + minutos;

} else {
total = (int) Double.parseDouble(valor.replace(",", "."));
}

dados.put(destino, new BigDecimal(total));

} catch (Exception e) {
erros.add("Erro hora linha " + linha + " campo " + col);
}
}

    private boolean isRowEmpty(Row row) {
        for (int i = 0; i < row.getLastCellNum(); i++) {
            Cell c = row.getCell(i);
            if (c != null && c.getCellType() != Cell.CELL_TYPE_BLANK) {
                return false;
            }
        }
        return true;
    }

    private Iterator<Row> getPlanilha(byte[] file) throws Exception {
        Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(file));
        return wb.getSheetAt(0).iterator();
    }

    private byte[] obterArquivoImportador(JdbcWrapper jdbc, BigDecimal cod) throws Exception {

        NativeSql sql = new NativeSql(jdbc);
        sql.appendSql("SELECT ARQUIVO FROM AD_IMPOS WHERE CODIMP = :COD");
        sql.setNamedParameter("COD", cod);

        ResultSet rs = sql.executeQuery();

        if (rs.next()) {
            return getBytesFile(rs, "ARQUIVO");
        }
        return null;
    }

    private byte[] getBytesFile(ResultSet rs, String colName) throws Exception {

        int length;
        InputStream in = rs.getBinaryStream(colName);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        StringBuffer buf = new StringBuffer();

        byte[] b = new byte[2048];
        boolean hasFileInfo = false;
        boolean writeDirectly = false;
        int offset = 0;

        while ((length = in.read(b)) > 0) {

            if (writeDirectly) {
                baos.write(b, 0, length);
                continue;
            }

            offset = buf.length();
            buf.append(new String(b));

            if (!hasFileInfo && buf.length() >= 25 &&
                "__start_fileinformation__".equals(buf.substring(0, 25))) {
                hasFileInfo = true;
            }

            if (hasFileInfo) {
                int i = buf.indexOf("__end_fileinformation__");
                if (i <= -1) continue;

                i += 23;
                baos.write(b, i, length - (i -= offset));
                writeDirectly = true;
                continue;
            }

            baos.write(b, 0, length);
            writeDirectly = true;
        }

        baos.flush();
        in.close();

        return baos.toByteArray();
    }
    
    private BigDecimal buscarCodParc(JdbcWrapper jdbc, BigDecimal codMatriz) {

        try {
            NativeSql sql = new NativeSql(jdbc);

            sql.appendSql("SELECT CODPARC FROM TGFPAR WHERE AD_CODPARCMATRIZSNK = :COD");
            sql.setNamedParameter("COD", codMatriz);

            ResultSet rs = sql.executeQuery();

            if (rs.next()) {
                return rs.getBigDecimal("CODPARC");
            }

        } catch (Exception e) {
            e.printStackTrace();
        }

        return BigDecimal.ZERO;
    }
    
    private BigDecimal buscarCodUsu(JdbcWrapper jdbc, BigDecimal codMatriz) {

        try {
            NativeSql sql = new NativeSql(jdbc);

            sql.appendSql("SELECT CODUSU FROM TSIUSU WHERE AD_CODEXECMATRIZ = :COD");
            sql.setNamedParameter("COD", codMatriz);

            ResultSet rs = sql.executeQuery();

            if (rs.next()) {
                return rs.getBigDecimal("CODUSU");
            }

        } catch (Exception e) {
            e.printStackTrace();
        }

        return BigDecimal.ZERO;
    }
    
    private void processaTexto(Row row, Map<String, Integer> map, String col,
            Map<String, Object> dados, List<String> erros,
            int linha, String destino) {

try {
Integer idx = map.get(normaliza(col));

if (idx == null) {
erros.add("Linha " + linha + ": coluna " + col + " não encontrada.");
return;
}

Cell cell = row.getCell(idx);

if (cell == null) {
dados.put(destino, "");
return;
}

String valor = "";

switch (cell.getCellType()) {
case Cell.CELL_TYPE_STRING:
 valor = cell.getStringCellValue();
 break;

case Cell.CELL_TYPE_NUMERIC:
 valor = String.valueOf(cell.getNumericCellValue());
 break;

case Cell.CELL_TYPE_BOOLEAN:
 valor = String.valueOf(cell.getBooleanCellValue());
 break;

default:
 valor = cell.toString();
}

dados.put(destino, valor.trim());

} catch (Exception e) {
erros.add("Erro texto linha " + linha + " campo " + col);
}
}
    
    private void validarLinha(
            Map<String, Object> d,
            List<String> erros,
            int linha
    ) {

        // 🔴 CAMPOS OBRIGATÓRIOS
        if (d.get("NUMOS") == null) {
            erros.add("Linha " + linha + ": NUMOS obrigatório");
        }

        if (d.get("NUMSUBOS") == null) {
            erros.add("Linha " + linha + ": SUBOS obrigatório");
        }

        if (d.get("DTEXECUCAO") == null) {
            erros.add("Linha " + linha + ": Data execução obrigatória");
        }

        if (d.get("CODUSUSOLICITANTE") == null || ((BigDecimal)d.get("CODUSUSOLICITANTE")).compareTo(BigDecimal.ZERO) <= 0) {
            erros.add("Linha " + linha + ": Usuário inválido");
        }

        if (d.get("CODPARC") == null || ((BigDecimal)d.get("CODPARC")).compareTo(BigDecimal.ZERO) <= 0) {
            erros.add("Linha " + linha + ": Parceiro inválido");
        }

        // 🔴 HORAS NÃO PODEM SER NEGATIVAS
        validarHora(d, erros, linha, "HRINI");
        validarHora(d, erros, linha, "HRFIN");
        validarHora(d, erros, linha, "INTERVALO");
        validarHora(d, erros, linha, "QTDHORAS");
    }
    
    private void validarHora(Map<String, Object> d, List<String> erros, int linha, String campo) {

        Object v = d.get(campo);

        if (v == null) {
            erros.add("Linha " + linha + ": " + campo + " obrigatório");
            return;
        }

        try {
            BigDecimal bd = (BigDecimal) v;

            if (bd.compareTo(BigDecimal.ZERO) < 0) {
                erros.add("Linha " + linha + ": " + campo + " inválido (negativo)");
            }

        } catch (Exception e) {
            erros.add("Linha " + linha + ": " + campo + " inválido");
        }
    }
}