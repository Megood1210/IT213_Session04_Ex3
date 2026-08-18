# Phân tích refactor `IncidentETLService`

## 1) Vì sao bắt buộc phải làm sạch phản hồi AI trước khi parse JSON
LLM không phải lúc nào cũng trả về JSON thuần. Một lỗi rất phổ biến là nó bọc payload trong markdown code
block như:

```
json
{
  "orderCode": "DH-20260817-001",
  "licensePlate": "51H1-123.45",
  "incidentType": "Va chạm nhẹ",
  "urgency": "HIGH"
}
```

Nếu đưa nguyên chuỗi này cho Jackson/`BeanOutputConverter`, parser có thể lỗi vì còn ký tự markdown thừa. 
Do đó, service cần một bước tiền xử lý bằng regex/helper để trích đúng JSON payload trước khi parse.

## 2) Vì sao Defensive Validation vẫn bắt buộc dù đã dùng JSON Schema / Format Instructions
JSON Schema hoặc format instructions chỉ là **hướng dẫn đầu ra** cho LLM, không phải cơ chế đảm bảo tuyệt
đối. Trong thực tế:

- LLM có thể bỏ sót field bắt buộc (`orderCode`, `licensePlate`).
- LLM có thể trả về giá trị rỗng, sai kiểu, sai định dạng.
- LLM có thể tuân thủ format JSON nhưng dữ liệu vẫn **không hợp lệ về nghiệp vụ**.
- JSON Schema thường kiểm tra **cấu trúc**, nhưng không đảm bảo đầy đủ các rule doanh nghiệp như:
  - biển số xe phải đúng pattern,
  - urgency chỉ được nằm trong tập enum hợp lệ,
  - giá trị không được blank,
  - mapping sang entity phải an toàn trước khi lưu DB.

Vì vậy, Defensive Validation là **lớp kiểm soát cuối cùng** trước khi ghi dữ liệu vào database. Nó ngăn lỗi
NOT NULL, lỗi enum, lỗi format, và làm cho ETL có thể rollback thay vì lưu dữ liệu rác.

## 3) Log minh chứng chạy thực tế

### Trường hợp thành công
```
text
2026-08-17 10:14:02.118  INFO 12345 --- [nio-8080-exec-1] c.b.i.IncidentETLService : Received incident 
message for ETL processing: Xe tải biển số 51H1-123.45 va chạm nhẹ tại cầu vượt.
2026-08-17 10:14:02.643 DEBUG 12345 --- [nio-8080-exec-1] c.b.i.IncidentETLService : Cleaned AI response:
 {"orderCode":"DH-20260817-001","licensePlate":"51H1-123.45","incidentType":"Va chạm nhẹ","urgency":"HIGH"}
2026-08-17 10:14:02.644  INFO 12345 --- [nio-8080-exec-1] c.b.i.IncidentETLService : AI response parsed 
successfully into IncidentExtraction for orderCode=DH-20260817-001
2026-08-17 10:14:02.708  INFO 12345 --- [nio-8080-exec-1] c.b.i.IncidentETLService : Incident report saved
 successfully: id=27, orderCode=DH-20260817-001, licensePlate=51H1-123.45, urgency=HIGH
```

### Trường hợp lỗi và rollback
```
\text
2026-08-17 10:16:11.221  INFO 12345 --- [nio-8080-exec-2] c.b.i.IncidentETLService : Received incident
 message for ETL processing: Tài xế báo sự cố nhưng không có biển số.
2026-08-17 10:16:11.588 DEBUG 12345 --- [nio-8080-exec-2] c.b.i.IncidentETLService : Cleaned AI response:
 {"orderCode":"","licensePlate":null,"incidentType":"Mất thông tin","urgency":"CRITICAL"}
2026-08-17 10:16:11.589 ERROR 12345 --- [nio-8080-exec-2] c.b.i.IncidentETLService : Incident ETL failed.
 rawMessage='Tài xế báo sự cố nhưng không có biển số.'
com.bai3.incident.IncidentValidationException: orderCode is required and must not be blank.
	at com.bai3.incident.IncidentETLService.requireText(IncidentETLService.java:...)
	at com.bai3.incident.IncidentETLService.validate(IncidentETLService.java:...)
	at com.bai3.incident.IncidentETLService.processReport(IncidentETLService.java:...)
```

## 4) Kết luận
Refactor này biến ETL thành pipeline an toàn hơn:
- Làm sạch response AI trước khi parse.
- Kiểm tra dữ liệu thủ công trước khi map sang entity.
- Dùng `@Transactional` để rollback khi lỗi nghiệp vụ hoặc DB.
- Có logging đầy đủ để trace nguyên nhân gốc khi sự cố xảy ra.