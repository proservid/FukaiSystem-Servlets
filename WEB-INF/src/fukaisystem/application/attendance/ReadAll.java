package fukaisystem.application.attendance;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Vector;

import javax.servlet.ServletResponse;

import fukaisystem.dto.attendance.DataVectorDTO;
import fukaisystem.dto.attendance.FilterDTO;
import fukaisystem.foundation.ServiceFoundation;

/**
 * 全員分の集計データをを返す
 */
public class ReadAll extends ServiceFoundation {

	@Override
	public Object access(Connection c, ServletResponse response, Object o) throws IOException, SQLException {

		FilterDTO dto = cast(response, o, FilterDTO.class);
		if (dto == null) {
			return null;
		}
		LocalDate from;
		LocalDate to;
		String group = "";
		String having = "";
		if (dto.getMiddle() == 0) { // 年間
			from = LocalDate.of(dto.getCoarse(), 1, 1);
			to = from.plusYears(1);
			group = "YEAR(年月日)";
			having = "YEAR(年月日)=? AND ?=0";
		} else if (dto.getFine() == 0) { // 月間
			from = LocalDate.of(dto.getCoarse(), dto.getMiddle(), 1);
			to = from.plusMonths(1);
			group = "YEAR(年月日), MONTH(年月日)";
			having = "YEAR(年月日)=? AND MONTH(年月日)=?";

		} else {
			from = LocalDate.of(dto.getCoarse(), dto.getMiddle(), dto.getFine());
			to = from.plusDays(1);
			group = "年月日";
			having = "? IS NOT NULL AND ? IS NOT NULL";
		}

		Vector<Vector<Object>> dataVector = new Vector<>();
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT 人員CD,"
				+ "実労働合計 - 土休実労働 - 日曜実労働 AS 平日実労働,"
				+ "残業合計 - 土休残業 - 日曜残業 AS 平日残業,"
				+ "深夜合計 - 土休深夜 - 日曜深夜 AS 平日深夜,"
				+ "所定内合計 - 土休所定内 - 日曜所定内 AS 平日所定内,"
				+ "早出合計 - 土休早出 - 日曜早出 AS 平日早出,"
				+ "土休所定内, 日曜所定内, 所定内合計,"
				+ "土休早出, 日曜早出, 早出合計,"
				+ "土休残業, 日曜残業, 残業合計,"
				+ "土休深夜, 日曜深夜, 深夜合計,"
				+ "土休実労働, 日曜実労働, 実労働合計,"
				// 30分単位に切り捨てた端数（実労働のうち所定内・早出・残業・深夜のいずれにも計上されない分）
				+ "実労働合計 - 所定内合計 - 早出合計 - 残業合計 - 深夜合計 AS 切捨,"
				+ "遅早, 出勤, 土休, 日曜, 早出日数, 分刻日数, 欠勤, 前休 + 後休 + 有給 AS 有給"
				+ " FROM (SELECT 人員CD,"
				+ " SUM(実労働時間) AS 実労働合計,"
				+ " SUM(CASE WHEN 土休FLG='true' THEN 実労働時間 ELSE 0 END) AS 土休実労働,"
				+ " SUM(CASE WHEN 日曜FLG='true' THEN 実労働時間 ELSE 0 END) AS 日曜実労働,"
				// 所定内は切り捨てを行わない実時間のため、保持している値をそのまま合計する
				+ " SUM(所定内) AS 所定内合計,"
				+ " SUM(CASE WHEN 土休FLG='true' THEN 所定内 ELSE 0 END) AS 土休所定内,"
				+ " SUM(CASE WHEN 日曜FLG='true' THEN 所定内 ELSE 0 END) AS 日曜所定内,"
				// 早出は早出FLGの日のみが対象。所定内・残業・深夜のいずれとも重ならない
				+ " SUM(早出) AS 早出合計,"
				+ " SUM(CASE WHEN 土休FLG='true' THEN 早出 ELSE 0 END) AS 土休早出,"
				+ " SUM(CASE WHEN 日曜FLG='true' THEN 早出 ELSE 0 END) AS 日曜早出,"
				// 深夜労働はすべて残業に含まれるため、表示する残業からは深夜分を除く。
				// 深夜労働は残業として計上した区間から算出するため時間外労働を下回ることはないが、
				// 念のため下回る場合は残業を0とする。
				+ " SUM(CASE WHEN 時間外労働 > 深夜労働 THEN 時間外労働 - 深夜労働 ELSE 0 END) AS 残業合計,"
				+ " SUM(CASE WHEN 土休FLG='true' AND 時間外労働 > 深夜労働 THEN 時間外労働 - 深夜労働 ELSE 0 END) AS 土休残業,"
				+ " SUM(CASE WHEN 日曜FLG='true' AND 時間外労働 > 深夜労働 THEN 時間外労働 - 深夜労働 ELSE 0 END) AS 日曜残業,"
				+ " SUM(深夜労働) AS 深夜合計,"
				+ " SUM(CASE WHEN 土休FLG='true' THEN 深夜労働 ELSE 0 END) AS 土休深夜,"
				+ " SUM(CASE WHEN 日曜FLG='true' THEN 深夜労働 ELSE 0 END) AS 日曜深夜,"
				+ " SUM(遅刻早退) AS 遅早,"
				+ " SUM(CASE WHEN 欠勤FLG='false' AND 有給FLG='false' AND 代休FLG='false' THEN 1 ELSE 0 END) AS 出勤,"
				+ " SUM(CASE WHEN 土休FLG='true' THEN 1 ELSE 0 END) AS 土休,"
				+ " SUM(CASE WHEN 日曜FLG='true' THEN 1 ELSE 0 END) AS 日曜,"
				+ " SUM(CASE WHEN 早出FLG='true' THEN 1 ELSE 0 END) AS 早出日数,"
				+ " SUM(CASE WHEN 分刻FLG='true' THEN 1 ELSE 0 END) AS 分刻日数,"
				+ " SUM(CASE WHEN 欠勤FLG='true' THEN 1 ELSE 0 END) AS 欠勤,"
				+ " SUM(CASE WHEN 前休FLG='true' THEN 0.5 ELSE 0 END) AS 前休,"
				+ " SUM(CASE WHEN 後休FLG='true' THEN 0.5 ELSE 0 END) AS 後休,"
				+ " SUM(CASE WHEN 有給FLG='true' THEN 1 ELSE 0 END) AS 有給"
				+ " FROM T_日次集計 WHERE 年月日>=? AND 年月日<?"
				+ " GROUP BY " + group + ", 人員CD HAVING " + having + ") a"
			);
		) {
			int i = 1;
			ps.setObject(i++, from);
			ps.setObject(i++, to);
			ps.setInt(i++, dto.getCoarse());
			ps.setInt(i++, dto.getMiddle());
			ResultSet rs = ps.executeQuery();
			while (rs.next()) {
				Vector<Object> v = new Vector<>();
				v.add(rs.getInt("人員CD"));
				v.add(rs.getInt("人員CD"));
				v.add(rs.getInt("平日所定内"));
				v.add(rs.getInt("土休所定内"));
				v.add(rs.getInt("日曜所定内"));
				v.add(rs.getInt("所定内合計"));
				v.add(rs.getInt("平日早出"));
				v.add(rs.getInt("土休早出"));
				v.add(rs.getInt("日曜早出"));
				v.add(rs.getInt("早出合計"));
				v.add(rs.getInt("平日残業"));
				v.add(rs.getInt("土休残業"));
				v.add(rs.getInt("日曜残業"));
				v.add(rs.getInt("残業合計"));
				v.add(rs.getInt("平日深夜"));
				v.add(rs.getInt("土休深夜"));
				v.add(rs.getInt("日曜深夜"));
				v.add(rs.getInt("深夜合計"));
				v.add(rs.getInt("平日実労働"));
				v.add(rs.getInt("土休実労働"));
				v.add(rs.getInt("日曜実労働"));
				v.add(rs.getInt("実労働合計"));
				v.add(rs.getInt("切捨"));
				v.add(rs.getInt("遅早"));
				v.add(rs.getInt("出勤"));
				v.add(rs.getInt("土休"));
				v.add(rs.getInt("日曜"));
				v.add(rs.getInt("早出日数"));
				v.add(rs.getInt("分刻日数"));
				v.add(rs.getInt("欠勤"));
				v.add(rs.getFloat("有給"));
				dataVector.add(v);
			}
		}
		return new DataVectorDTO(dataVector);
	}
}
