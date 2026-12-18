import { Module } from '@nestjs/common';
import { ExampleController } from './example.controller';
import { HayaiService, settingsFromEnv } from './hayai.service';

@Module({
  controllers: [ExampleController],
  providers: [
    { provide: HayaiService, useFactory: () => new HayaiService(settingsFromEnv()) },
  ],
})
export class AppModule {}
