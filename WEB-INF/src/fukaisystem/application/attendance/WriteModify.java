package fukaisystem.application.attendance;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.sql.Date;
import java.util.List;
import java.util.Map;

import javax.servlet.ServletResponse;

import fukaisystem.dto.attendance.ModifiedDTO;
import fukaisystem.foundation.ServiceFoundation;

/**
 * 打刻修正データを登録し、修正日時を返す
 *
 * <p>
 * 1 行には修正後の全項目（出勤・外出・戻り・退勤・各FLG・備考）を登録する（全項目方式）。
 * 時刻の NULL は「時刻なし（クリア）」を意味し、読込時（{@link ReadRecords}）は
 * 最新の修正行で T_打刻 の値を置き換える。
 *
 * <p>
 * 連番は {@code (SELECT COUNT(*) + 1 …)} で採番するため、数える処理と登録の間に
 * 同じ年月日・人員の登録が割り込むと連番が重複する。これを防ぐため、
 * 登録の前に対象年月日の範囲をロックし、以降の登録を待たせる。
 * また複数件をひとつのトランザクションで登録するので、途中で失敗しても
 * 一部だけ登録された状態にはならない。
 */
public class WriteModify extends ServiceFoundation {

	@Override
	public Object transaction(Connection c, ServletResponse response, Object o) throws IOException, SQLException {
		ModifiedDTO dto = cast(response, o, ModifiedDTO.class);
		if (dto == null) {
			return null; // cast() がクライアントに送信済み
		}
		return insert(c, dto); // null を返すと access() がロールバックする
	}

	/**
	 * 打刻修正データを T_打刻修正 に登録する（{@link RegisterModify} と共用）
	 *
	 * @param c Connectionオブジェクト（トランザクションは呼び出し元が管理する）
	 * @param dto 打刻修正データ
	 * @return 修正日時。年月日または修正データがない場合は null
	 * @throws SQLException 登録に失敗した場合
	 */
	protected LocalDateTime insert(Connection c, ModifiedDTO dto) throws SQLException {
		if (dto.getDate() == null || dto.getMap() == null) {
			return null;
		}
		Date date = new Date(dto.getDate().getTime()); // java.util.Date を java.sql.Date に変換
		Map<Integer, List<Object>> map = dto.getMap();

		// 連番を数えてから登録し終えるまで、同じ年月日への登録を割り込ませない
		lock(c, "T_打刻修正", "年月日=?", date);

		LocalDateTime now = LocalDateTime.now();
		try (
			PreparedStatement ps = c.prepareStatement(
				// 列の追加・削除で並びに依存しないよう、列名を明記する。
				// 出勤時刻〜備考の値の順は、クライアントの EditTable#getModifiedMap が返すリストの順と一致させる
				"INSERT INTO T_打刻修正"
					+ " (年月日, 人員CD, 修正ID, 出勤時刻, 外出時刻, 戻り時刻, 退勤時刻,"
					+ " 早出FLG, 分刻FLG, 前休FLG, 後休FLG, 有給FLG, 代休FLG, 備考, 修正日時, 削除日時)"
					+ " VALUES(?, ?, (SELECT COUNT(*) + 1 FROM T_打刻修正 WHERE 年月日=? AND 人員CD=?),"
					+ " ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
			);
		) {
			for (Map.Entry<Integer, List<Object>> m : map.entrySet()) {
				int i = 1;
				ps.setDate(i++, date);
				ps.setInt(i++, m.getKey());
				ps.setDate(i++, date);
				ps.setInt(i++, m.getKey());
				for (Object value : m.getValue()) {
					ps.setObject(i++, value == null ? null : value);
				}
				ps.setObject(i++, now);
				ps.setNull(i++, Types.TIMESTAMP);
				ps.addBatch();
			}
			ps.executeBatch();
		}

		return now; // 修正日時
	}
}
