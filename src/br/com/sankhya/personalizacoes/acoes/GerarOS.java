package br.com.sankhya.personalizacoes.acoes;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.*;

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

public class GerarOS implements AcaoRotinaJava {

    @Override
    public void doAction(ContextoAcao ctx) throws Exception {

        JdbcWrapper jdbc = null;
        SessionHandle hnd = null;
        ResultSet rs = null;

        BigDecimal codimp = (BigDecimal) ctx.getLinhas()[0].getCampo("CODIMP");

        try {
            hnd = JapeSession.open();
            hnd.setFindersMaxRows(-1);

            EntityFacade entity = EntityFacadeFactory.getDWFFacade();
            jdbc = entity.getJdbcWrapper();
            jdbc.openSession();

            Set<BigDecimal> codParcSet = new HashSet<>();
            Set<BigDecimal> codUsuSet  = new HashSet<>();
            List<Map<String, Object>> lista = new ArrayList<>();

            NativeSql sql = new NativeSql(jdbc);
            sql.appendSql("SELECT * FROM AD_ORDENSSERVICO WHERE CODIMP = :CODIMP");
            sql.setNamedParameter("CODIMP", codimp);
            rs = sql.executeQuery();

            while (rs.next()) {
                Map<String, Object> d = new HashMap<>();
                BigDecimal codParc = toBigDecimal(rs.getObject("CODPARC"));
                BigDecimal codUsu  = toBigDecimal(rs.getObject("CODUSUSOLICITANTE"));
                codParcSet.add(codParc);
                codUsuSet.add(codUsu);
                d.put("NUMOS",     toBigDecimal(rs.getObject("NUMOS")));
                d.put("NUMSUBOS",  toBigDecimal(rs.getObject("NUMSUBOS")));
                d.put("CODPARC",   codParc);
                d.put("CODUSU",    codUsu);
                d.put("DT",        rs.getTimestamp("DTEXECUCAO"));
                d.put("HRINI",     toBigDecimal(rs.getObject("HRINI")));
                d.put("HRFIN",     toBigDecimal(rs.getObject("HRFIN")));
                d.put("INTERVALO", toBigDecimal(rs.getObject("INTERVALO")));
                d.put("SOLUCAO",   rs.getString("SOLUCAO"));
                lista.add(d);
            }

            if (lista.isEmpty()) {
                throw new MGEModelException("Nenhum dado encontrado.");
            }

            buscarSet(jdbc, "TGFPAR", "CODPARC", codParcSet);
            buscarSet(jdbc, "TSIUSU", "CODUSU",  codUsuSet);

            // Agrupar por OS
            Map<BigDecimal, List<Map<String, Object>>> agrupado = new LinkedHashMap<>();
            for (Map<String, Object> d : lista) {
                BigDecimal numos = toBigDecimal(d.get("NUMOS"));
                agrupado.computeIfAbsent(numos, k -> new ArrayList<>()).add(d);
            }

            JapeWrapper cabDao = JapeFactory.dao("OrdemServico");

            int criadas   = 0;
            int ignoradas = 0;

            for (BigDecimal numos : agrupado.keySet()) {

                List<Map<String, Object>> itens = agrupado.get(numos);
                if (itens == null || itens.isEmpty()) continue;

                if (existeOS(jdbc, numos)) {
                    ignoradas++;
                    continue;
                }

                Map<String, Object> header = itens.get(0);
                BigDecimal codParc = toBigDecimal(header.get("CODPARC"));
                BigDecimal codUsu  = toBigDecimal(header.get("CODUSU"));
                Timestamp  dt      = (Timestamp) header.get("DT");

                if (dt == null) {
                    throw new MGEModelException("Data da execução deve ser informada.");
                }

                // Cabeçalho via JAPE (sem validação de intervalo)
                cabDao.create()
                    .set("NUMOS",             numos)
                    .set("CODPARC",           codParc)
                    .set("CODUSUSOLICITANTE", codUsu)
                    .set("CODUSURESP",        codUsu)
                    .set("DHCHAMADA",         dt)
                    .set("SITUACAO",          "A")
                    .set("CODCENCUS",         new BigDecimal(100019))
                    .set("NUMCONTRATO",       new BigDecimal(720))
                    .set("CODCONTATO",        new BigDecimal(1))
                    .save();

                // Itens via SQL nativo — bypassa a validação "Intervalo maior que tempo gasto"
                for (Map<String, Object> item : itens) {

                    BigDecimal numItem   = toBigDecimal(item.get("NUMSUBOS"));
                    // Staging table já armazena em HHMM (processaHora: "08:30" → 830)
                    BigDecimal hrIni     = toBigDecimal(item.get("HRINI"));
                    BigDecimal hrFin     = toBigDecimal(item.get("HRFIN"));
                    BigDecimal intervalo = toBigDecimal(item.get("INTERVALO"));

                    // Rejeita envio se os minutos do HHMM forem inválidos (> 59)
                    validarHHMM(hrIni,     "HRINI",     numos, numItem);
                    validarHHMM(hrFin,     "HRFIN",     numos, numItem);
                    validarHHMM(intervalo, "INTERVALO", numos, numItem);

                    // TEMPGASTO: converte HHMM → minutos, calcula diferença, volta para HHMM
                    int hrIniMin  = (hrIni.intValue()     / 100) * 60 + (hrIni.intValue()     % 100);
                    int hrFinMin  = (hrFin.intValue()     / 100) * 60 + (hrFin.intValue()     % 100);
                    int intervMin = (intervalo.intValue() / 100) * 60 + (intervalo.intValue() % 100);
                    int tempGastoMin = hrFinMin - hrIniMin - intervMin;
                    if (tempGastoMin < 0) tempGastoMin = 0;
                    BigDecimal tempGasto = minutosParaHHMM(tempGastoMin);

                    Timestamp dtItem = (Timestamp) item.get("DT");
                    String solucao   = (String) item.get("SOLUCAO");

                    NativeSql ins = new NativeSql(jdbc);
                    ins.appendSql(
                        "INSERT INTO TCSITE " +
                        "(NUMOS, NUMITEM, CODSERV, CODPROD, CODUSU, GRAUDIFIC, RETRABALHO, " +
                        " DHPREVISTA, INICEXEC, HRINICIAL, HRFINAL, INTERVALO, TEMPGASTO, " +
                        " SOLUCAO, CODOCOROS, CODSIT, COBRAR, LIBERADO) " +
                        "VALUES " +
                        "(:NUMOS, :NUMITEM, :CODSERV, :CODPROD, :CODUSU, :GRAUDIFIC, :RETRABALHO, " +
                        " :DHPREVISTA, :INICEXEC, :HRINICIAL, :HRFINAL, :INTERVALO, :TEMPGASTO, " +
                        " :SOLUCAO, :CODOCOROS, :CODSIT, :COBRAR, :LIBERADO)"
                    );
                    ins.setNamedParameter("NUMOS",       numos);
                    ins.setNamedParameter("NUMITEM",     numItem);
                    ins.setNamedParameter("CODSERV",     new BigDecimal(42));
                    ins.setNamedParameter("CODPROD",     new BigDecimal(3539));
                    ins.setNamedParameter("CODUSU",      codUsu);
                    ins.setNamedParameter("GRAUDIFIC",   new BigDecimal(1));
                    ins.setNamedParameter("RETRABALHO",  "N");
                    ins.setNamedParameter("DHPREVISTA",  dtItem);
                    ins.setNamedParameter("INICEXEC",    dtItem);
                    ins.setNamedParameter("HRINICIAL",   hrIni);
                    ins.setNamedParameter("HRFINAL",     hrFin);
                    ins.setNamedParameter("INTERVALO",   intervalo);
                    ins.setNamedParameter("TEMPGASTO",   tempGasto);
                    ins.setNamedParameter("SOLUCAO",     solucao);
                    ins.setNamedParameter("CODOCOROS",   new BigDecimal(1));
                    ins.setNamedParameter("CODSIT",      new BigDecimal(22));
                    ins.setNamedParameter("COBRAR",      "N");
                    ins.setNamedParameter("LIBERADO",    "S");
                    ins.executeUpdate();
                }

                criadas++;
            }

            ctx.setMensagemRetorno("OS geradas: " + criadas + " | Ignoradas: " + ignoradas);

        } catch (Exception e) {
            e.printStackTrace();
            ctx.mostraErro("Erro ao gerar OS: " + e.getMessage());
        } finally {
            JdbcUtils.closeResultSet(rs);
            JdbcWrapper.closeSession(jdbc);
            JapeSession.close(hnd);
        }
    }

    private BigDecimal toBigDecimal(Object obj) {
        if (obj == null) return BigDecimal.ZERO;
        if (obj instanceof BigDecimal) return (BigDecimal) obj;
        if (obj instanceof Integer)    return new BigDecimal((Integer) obj);
        if (obj instanceof Long)       return new BigDecimal((Long) obj);
        if (obj instanceof Double)     return BigDecimal.valueOf((Double) obj);
        return new BigDecimal(obj.toString());
    }

    private Set<BigDecimal> buscarSet(JdbcWrapper jdbc, String tabela, String campo,
                                      Set<BigDecimal> valores) throws Exception {
        Set<BigDecimal> retorno = new HashSet<>();
        if (valores.isEmpty()) return retorno;
        StringBuilder in = new StringBuilder();
        for (BigDecimal v : valores) {
            if (in.length() > 0) in.append(",");
            in.append(v);
        }
        NativeSql sql = new NativeSql(jdbc);
        sql.appendSql("SELECT " + campo + " FROM " + tabela
                + " WHERE " + campo + " IN (" + in + ")");
        ResultSet rs = sql.executeQuery();
        while (rs.next()) retorno.add(rs.getBigDecimal(campo));
        return retorno;
    }

    private boolean existeOS(JdbcWrapper jdbc, BigDecimal numos) throws Exception {
        NativeSql sql = new NativeSql(jdbc);
        sql.appendSql("SELECT 1 FROM TCSOSE WHERE NUMOS = :NUMOS");
        sql.setNamedParameter("NUMOS", numos);
        ResultSet rs = sql.executeQuery();
        return rs.next();
    }

    // Converte total de minutos (ex.: 213) para formato HHMM (ex.: 333 = 3h33m)
    private BigDecimal minutosParaHHMM(int totalMinutos) {
        return new BigDecimal((totalMinutos / 60) * 100 + (totalMinutos % 60));
    }

    // Rejeita o envio caso os minutos do valor HHMM excedam 59
    private void validarHHMM(BigDecimal hhmm, String campo, BigDecimal numos, BigDecimal numItem)
            throws MGEModelException {
        int mm = hhmm.intValue() % 100;
        if (mm > 59) {
            String msg = "OS " + numos + " item " + numItem + ": campo " + campo
                + " possui minutos inválidos (" + mm + "). Envio rejeitado.";
            System.err.println(msg);
            throw new MGEModelException(msg);
        }
    }
}