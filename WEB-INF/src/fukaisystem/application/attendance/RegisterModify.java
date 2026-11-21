package fukaisystem.application.attendance;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;

import javax.servlet.ServletResponse;

import fukaisystem.dto.attendance.RegisterModifyDTO;

/**
 * 「修正を反映」の登録を行い、修正日時を返す
 *
 * <p>打刻修正（T_打刻修正）と日次集計（T_日次集計）をひとつのトランザクションで登録する。
 * 別々のリクエストで登録すると、修正の登録後に日次集計の登録だけが失敗した場合に
 * 修正だけが残り、日次集計が古いまま（例: 有給にしたのに欠勤のまま）になるため。
 * どちらかが失敗すれば {@code access()} が両方をロールバックする。
 *
 * <p>打刻修正の登録処理（連番のためのロックを含む）は {@link WriteModify#insert} を継承して共用し、
 * 日次集計の登録は {@link WriteWorkDaily#merge} を共用する。
 */
public class RegisterModify extends WriteModify {

	@Override
	public Object transaction(Connection c, ServletResponse response, Object o) throws IOException, SQLException {
		RegisterModifyDTO dto = cast(response, o, RegisterModifyDTO.class);
		if (dto == null) {
			return null; // cast() がクライアントに送信済み
		}
		LocalDateTime now = insert(c, dto.getModified());
		if (now == null) {
			return null; // 修正データなし。access() がロールバックする
		}
		WriteWorkDaily.merge(c, dto.getWorkDailies().getWorkDailies());
		return now; // 修正日時。null を返すと access() がロールバックしてしまう
	}
}
